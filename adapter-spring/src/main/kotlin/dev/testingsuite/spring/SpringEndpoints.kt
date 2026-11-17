package dev.testingsuite.spring

import dev.testingsuite.adapter.scan.TypeNames
import dev.testingsuite.model.Config
import dev.testingsuite.model.Group
import dev.testingsuite.model.KafkaBinding
import dev.testingsuite.model.Kind
import dev.testingsuite.model.Origin
import dev.testingsuite.model.ParamKind
import dev.testingsuite.model.Point
import dev.testingsuite.model.Protocols
import dev.testingsuite.model.RestBinding
import dev.testingsuite.model.RestParam
import dev.testingsuite.model.Source
import org.springframework.beans.BeanUtils
import org.springframework.context.ApplicationContext
import org.springframework.core.DefaultParameterNameDiscoverer
import org.springframework.core.MethodParameter
import org.springframework.core.annotation.AnnotatedElementUtils
import org.springframework.util.ClassUtils
import org.springframework.util.ReflectionUtils
import java.lang.reflect.Method
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType

/** What the running application has, as endpoints.yaml writes it. */
internal class Listing(val groups: List<Group>, val warnings: List<String>)

/**
 * Lists the entry points of a running Spring application: REST handlers (Spring MVC) and `@KafkaListener` methods.
 * Topics are taken as they are written in the annotations, placeholders included, because endpoints.yaml keeps them so.
 */
internal object SpringEndpoints {
    /** What [list] sees completely; only these are compared in the drift check. */
    val LISTABLE: Set<Pair<Kind, String>> = setOf(Kind.ENTRY to Protocols.REST, Kind.ENTRY to Protocols.KAFKA)

    fun list(context: ApplicationContext, config: Config): Listing {
        val warnings = ArrayList<String>()
        val groups = ArrayList<Group>()
        if (ClassUtils.isPresent(MVC_MAPPING, SpringEndpoints::class.java.classLoader)) groups += MvcEndpoints.list(context, config, warnings)
        if (KafkaWiring.available()) groups += KafkaListeners.list(context, config, warnings)
        return Listing(groups.sortedBy { it.id }, warnings)
    }

    /** The classes the scanner looks at: those of `scan.packages`, or all but the frameworks' own. */
    fun included(type: Class<*>, config: Config): Boolean {
        val name = type.name
        if (config.scanPackages.isNotEmpty()) return config.scanPackages.any { name == it || name.startsWith("$it.") }
        return FRAMEWORKS.none { name.startsWith(it) }
    }

    /** A Java method name that is not taken yet: `create`, then `create2`, ... */
    fun unique(name: String, taken: MutableSet<String>): String {
        var candidate = name
        var n = 2
        while (!taken.add(candidate)) candidate = name + n++
        return candidate
    }

    fun groupName(type: Class<*>, kind: Kind): String = type.simpleName + if (kind == Kind.ENTRY) "Driver" else "Stub"

    private const val MVC_MAPPING = "org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping"
    private val FRAMEWORKS = listOf("org.springframework.", "springfox.", "org.springdoc.", "io.swagger.")
}

/** Spring MVC: the only place that loads its classes. */
private object MvcEndpoints {
    private val names = DefaultParameterNameDiscoverer()

    fun list(context: ApplicationContext, config: Config, warnings: MutableList<String>): List<Group> {
        val byClass = LinkedHashMap<Class<*>, MutableList<Pair<Point, String>>>()
        val mappings = context.getBeansOfType(org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping::class.java).values
        for (mapping in mappings) {
            for ((info, handler) in mapping.handlerMethods) {
                val owner = ClassUtils.getUserClass(handler.beanType)
                if (!SpringEndpoints.included(owner, config)) continue
                val methods = info.methodsCondition.methods.map { it.name }.sorted()
                if (methods.isEmpty()) {
                    warnings += "${owner.name}.${handler.method.name} takes every HTTP method; endpoints.yaml needs one: add it by hand (origin: manual)"
                    continue
                }
                val params = handler.methodParameters.mapNotNull { param(it, owner, handler.method, warnings) }
                val response = responseType(handler.method.genericReturnType)
                for (method in methods) for (path in info.patternValues.sorted()) {
                    val binding = RestBinding(method, path, params, response)
                    val point = Point(Protocols.restPointId(method, path), handler.method.name, binding)
                    byClass.getOrPut(owner) { ArrayList() } += point to handler.method.name
                }
            }
        }
        return byClass.map { (owner, points) ->
            val taken = HashSet<String>()
            val named = points.sortedBy { it.first.id }.map { (p, name) -> p.copy(javaName = SpringEndpoints.unique(name, taken)) }
            Group("entry:rest:${owner.name}", Kind.ENTRY, Protocols.REST, Origin.SCAN, SpringEndpoints.groupName(owner, Kind.ENTRY), named,
                Source(owner.name, TypeNames.artifactOf(owner)))
        }
    }

    private fun param(p: MethodParameter, owner: Class<*>, method: Method, warnings: MutableList<String>): RestParam? {
        p.initParameterNameDiscovery(names)
        val javaName = p.parameterName ?: "arg${p.parameterIndex}"
        val optional = p.parameterType == java.util.Optional::class.java
        val type = TypeNames.of(if (optional) p.nestedIfOptional().nestedGenericParameterType else p.genericParameterType)
        val where = "${owner.name}.${method.name}($javaName)"
        val pathVariable = p.getParameterAnnotation(org.springframework.web.bind.annotation.PathVariable::class.java)
        val requestParam = p.getParameterAnnotation(org.springframework.web.bind.annotation.RequestParam::class.java)
        val header = p.getParameterAnnotation(org.springframework.web.bind.annotation.RequestHeader::class.java)
        val body = p.getParameterAnnotation(org.springframework.web.bind.annotation.RequestBody::class.java)
        val isMap = Map::class.java.isAssignableFrom(p.parameterType)
        return when {
            pathVariable != null -> if (isMap) null.also { warnings += "$where takes all path variables as a map; they are not listed" }
            else RestParam(ParamKind.PATH, pathVariable.name.ifEmpty { pathVariable.value }.ifEmpty { javaName }, type, pathVariable.required && !optional)
            requestParam != null -> if (isMap) null.also { warnings += "$where takes all query parameters as a map; they are not listed" }
            else RestParam(
                ParamKind.QUERY, requestParam.name.ifEmpty { requestParam.value }.ifEmpty { javaName }, type,
                requestParam.required && !optional && requestParam.defaultValue == org.springframework.web.bind.annotation.ValueConstants.DEFAULT_NONE,
            )
            header != null -> if (isMap) null
            else RestParam(
                ParamKind.HEADER, header.name.ifEmpty { header.value }.ifEmpty { javaName }, type,
                header.required && !optional && header.defaultValue == org.springframework.web.bind.annotation.ValueConstants.DEFAULT_NONE,
            )
            body != null -> RestParam(ParamKind.BODY, javaName, type, body.required && !optional)
            // Spring reads a parameter of a simple type without annotation as an optional request parameter
            p.parameterAnnotations.isEmpty() && BeanUtils.isSimpleProperty(p.parameterType) && !isFramework(p.parameterType) ->
                RestParam(ParamKind.QUERY, javaName, type, required = false)
            else -> null
        }
    }

    private fun isFramework(type: Class<*>): Boolean = type.name.startsWith("jakarta.") || type.name.startsWith("org.springframework.")

    /** The body of the answer: what a `ResponseEntity`, a future or an async result holds; null if there is none. */
    private fun responseType(type: Type): String? {
        if (type == Void.TYPE || type == Void::class.java) return null
        if (type is ParameterizedType) {
            val raw = (type.rawType as Class<*>).name
            if (raw in WRAPPERS) {
                val inner = type.actualTypeArguments[0]
                return if (inner is WildcardType) null else responseType(inner)
            }
        }
        if (type is Class<*> && type.name in WRAPPERS) return null
        return TypeNames.of(type)
    }

    private val WRAPPERS = setOf(
        "org.springframework.http.ResponseEntity",
        "org.springframework.http.HttpEntity",
        "java.util.concurrent.CompletableFuture",
        "java.util.concurrent.CompletionStage",
        "java.util.concurrent.Callable",
        "org.springframework.web.context.request.async.DeferredResult",
    )
}

/** Spring for Apache Kafka: listener methods, with their topics as written. */
private object KafkaListeners {
    fun list(context: ApplicationContext, config: Config, warnings: MutableList<String>): List<Group> {
        val groups = ArrayList<Group>()
        val seen = HashSet<Class<*>>()
        for (name in context.beanDefinitionNames) {
            val type = context.getType(name, false)?.let { ClassUtils.getUserClass(it) } ?: continue
            if (!seen.add(type) || !SpringEndpoints.included(type, config)) continue
            val points = ArrayList<Pair<Point, String>>()
            ReflectionUtils.doWithMethods(type) { method ->
                for (listener in AnnotatedElementUtils.findMergedRepeatableAnnotations(method, org.springframework.kafka.annotation.KafkaListener::class.java)) {
                    points += pointsOf(type, method, listener, warnings)
                }
            }
            AnnotatedElementUtils.findMergedAnnotation(type, org.springframework.kafka.annotation.KafkaListener::class.java)?.let { listener ->
                warnings += "${type.name} is a class-level @KafkaListener with @KafkaHandler methods; its topics ${listener.topics.toList()} " +
                    "get the payload java.lang.Object: set payloadType in endpoints.yaml"
                listener.topics.forEach { topic ->
                    points += Point(Protocols.kafkaPointId(topic), "send", KafkaBinding(topic, "java.lang.Object")) to "send"
                }
            }
            if (points.isEmpty()) continue
            val taken = HashSet<String>()
            val named = points.distinctBy { it.first.id }.sortedBy { it.first.id }.map { (p, n) -> p.copy(javaName = SpringEndpoints.unique(n, taken)) }
            groups += Group("entry:kafka:${type.name}", Kind.ENTRY, Protocols.KAFKA, Origin.SCAN, SpringEndpoints.groupName(type, Kind.ENTRY), named,
                Source(type.name, TypeNames.artifactOf(type)))
        }
        return groups
    }

    private fun pointsOf(
        owner: Class<*>,
        method: Method,
        listener: org.springframework.kafka.annotation.KafkaListener,
        warnings: MutableList<String>,
    ): List<Pair<Point, String>> {
        val where = "${owner.name}.${method.name}"
        if (listener.topicPattern.isNotEmpty() || listener.topicPartitions.isNotEmpty()) {
            warnings += "$where listens to a topic pattern or to partitions; add its topics by hand (origin: manual)"
        }
        val (key, payload) = payloadOf(method) ?: run {
            warnings += "$where is a batch listener or has no payload parameter; it is not listed"
            return emptyList()
        }
        return listener.topics.map { topic -> Point(Protocols.kafkaPointId(topic), method.name, KafkaBinding(topic, payload, key)) to method.name }
    }

    /** The key type (if known) and the payload type a listener method takes. */
    private fun payloadOf(method: Method): Pair<String?, String>? {
        var key: String? = null
        var payload: String? = null
        method.parameters.forEachIndexed { i, parameter ->
            val type = method.genericParameterTypes[i]
            val raw = parameter.type
            val header = parameter.getAnnotation(org.springframework.messaging.handler.annotation.Header::class.java)
            when {
                header != null -> if (header.value.ifEmpty { header.name } == org.springframework.kafka.support.KafkaHeaders.RECEIVED_KEY) key = TypeNames.of(type)
                parameter.isAnnotationPresent(org.springframework.messaging.handler.annotation.Headers::class.java) -> Unit
                raw.name == "org.apache.kafka.clients.consumer.ConsumerRecord" -> {
                    val args = (type as? ParameterizedType)?.actualTypeArguments
                    key = args?.get(0)?.let { TypeNames.of(it) }
                    payload = args?.get(1)?.let { TypeNames.of(it) } ?: "java.lang.Object"
                }
                raw.name == "org.springframework.messaging.Message" ->
                    payload = (type as? ParameterizedType)?.actualTypeArguments?.get(0)?.let { TypeNames.of(it) } ?: "java.lang.Object"
                raw.name.startsWith("org.apache.kafka.") || raw.name.startsWith("org.springframework.kafka.") -> Unit
                List::class.java.isAssignableFrom(raw) && method.getAnnotation(org.springframework.kafka.annotation.KafkaListener::class.java)?.batch == "true" -> return null
                payload == null -> payload = TypeNames.of(type)
            }
        }
        return payload?.let { key to it }
    }
}
