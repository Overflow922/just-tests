package dev.testingsuite.spring

import dev.testingsuite.kafka.KafkaEntry
import dev.testingsuite.kafka.KafkaExits
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.producer.Callback
import org.apache.kafka.clients.producer.Producer
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.clients.producer.RecordMetadata
import org.apache.kafka.common.TopicPartition
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.kafka.config.KafkaListenerEndpointRegistry
import org.springframework.kafka.core.ConsumerFactory
import org.springframework.kafka.core.DefaultKafkaProducerFactory
import org.springframework.util.ClassUtils
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture

/**
 * The only place that knows about Spring for Apache Kafka. Applications without it never load these classes:
 * the launcher asks [available] first.
 */
internal object KafkaWiring {
    fun available(): Boolean =
        ClassUtils.isPresent("org.springframework.kafka.core.DefaultKafkaProducerFactory", KafkaWiring::class.java.classLoader)

    /** Makes every Kafka producer of the application publish to [exits] instead of a broker. */
    fun installProducerSeam(context: ConfigurableApplicationContext, exits: KafkaExits) {
        context.beanFactory.addBeanPostProcessor(ProducerSeam(exits))
    }

    /** Lets the tests call the application's `@KafkaListener` methods; null if it has none. */
    fun listenerEntry(context: ConfigurableApplicationContext): KafkaEntry? =
        context.getBeanProvider(KafkaListenerEndpointRegistry::class.java).ifAvailable?.let { SpringKafkaEntry(it, valueForm(context)) }

    private fun valueForm(context: ConfigurableApplicationContext): ValueForm {
        val factory = context.getBeanProvider(ConsumerFactory::class.java).ifAvailable ?: return ValueForm.OBJECT
        val configured = factory.valueDeserializer?.javaClass?.name
            ?: factory.configurationProperties[ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG]?.let { if (it is Class<*>) it.name else it.toString() }
        return ValueForm.of(configured.orEmpty())
    }

    /** Replaces the producer factory of the application by one whose producers publish to the tests. */
    private class ProducerSeam(private val exits: KafkaExits) : BeanPostProcessor {
        override fun postProcessAfterInitialization(bean: Any, beanName: String): Any =
            if (bean is DefaultKafkaProducerFactory<*, *>) ExitProducerFactory(bean.configurationProperties, exits) else bean
    }
}

/** A producer factory that never connects to a broker. */
internal class ExitProducerFactory(configs: Map<String, Any>, private val exits: KafkaExits) :
    DefaultKafkaProducerFactory<Any?, Any?>(configs) {

    override fun createRawProducer(rawConfigs: MutableMap<String, Any>): Producer<Any?, Any?> = exitProducer(exits)
}

/**
 * A producer that hands each record to [exits]. The value is what the application gave to the producer,
 * before any serialization: an object, or JSON text if the application serialized it itself.
 *
 * It is a dynamic proxy, because the methods of [Producer] differ between versions of the Kafka client
 * and the proxy does not care: whatever it does not know, it does nothing about.
 */
@Suppress("UNCHECKED_CAST")
private fun exitProducer(exits: KafkaExits): Producer<Any?, Any?> {
    val handler = InvocationHandler { proxy, method, args ->
        when (method.name) {
            "send" -> send(exits, args!![0] as ProducerRecord<*, *>, args.getOrNull(1) as Callback?)
            "partitionsFor" -> emptyList<Any>()
            "metrics" -> emptyMap<Any, Any>()
            "toString" -> "ExitProducer"
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args!![0]
            else -> defaultValue(method.returnType)
        }
    }
    return Proxy.newProxyInstance(Producer::class.java.classLoader, arrayOf<Class<*>>(Producer::class.java), handler) as Producer<Any?, Any?>
}

private fun send(exits: KafkaExits, record: ProducerRecord<*, *>, callback: Callback?): CompletableFuture<RecordMetadata> {
    val headers = LinkedHashMap<String, String>()
    record.headers().forEach { header -> headers[header.key()] = header.value()?.toString(Charsets.UTF_8) ?: "" }
    return try {
        exits.publish(record.topic(), record.key(), record.value(), headers)
        val metadata = RecordMetadata(TopicPartition(record.topic(), 0), 0L, 0, record.timestamp() ?: System.currentTimeMillis(), 0, 0)
        callback?.onCompletion(metadata, null)
        CompletableFuture.completedFuture(metadata)
    } catch (e: Exception) {
        callback?.onCompletion(null, e)
        CompletableFuture.failedFuture(e)
    }
}

private fun defaultValue(type: Class<*>): Any? = when (type) {
    java.lang.Boolean.TYPE -> false
    java.lang.Integer.TYPE -> 0
    java.lang.Long.TYPE -> 0L
    java.lang.Double.TYPE -> 0.0
    else -> null
}
