package dev.testingsuite.demo.orders;

import dev.testingsuite.demo.orders.Messages.ChargeRequest;
import dev.testingsuite.demo.orders.Messages.ChargeResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** The payment service, over REST. Passes the trace context on, which is the application's part of the bargain. */
@Component
class PaymentClient {
    private final RestClient client;

    PaymentClient(@Value("${payment.url}") String baseUrl) {
        this.client = RestClient.builder()
                .baseUrl(baseUrl)
                .requestInterceptor((request, body, execution) -> {
                    String traceparent = Trace.current();
                    if (traceparent != null) {
                        request.getHeaders().set(Trace.HEADER, traceparent);
                    }
                    return execution.execute(request, body);
                })
                .build();
    }

    ChargeResponse charge(ChargeRequest request) {
        return client.post()
                .uri("/charge")
                .body(request)
                .retrieve()
                .body(ChargeResponse.class);
    }
}
