package dev.testingsuite.demo.orders;

import dev.testingsuite.demo.orders.Messages.OrderRequest;
import dev.testingsuite.demo.orders.Messages.OrderView;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/orders")
class OrderController {
    private final OrderService service;

    OrderController(OrderService service) {
        this.service = service;
    }

    @PostMapping
    ResponseEntity<OrderView> create(@RequestBody OrderRequest request) {
        if (request.quantity() == null || request.quantity() <= 0) {
            return ResponseEntity.badRequest().build();
        }
        OrderView order = service.place(request);
        // 402: the payment service did not accept the charge
        return ResponseEntity.status("REJECTED".equals(order.status()) ? 402 : 201).body(order);
    }

    @GetMapping("/{id}")
    ResponseEntity<OrderView> get(@PathVariable("id") long id) {
        return service.find(id).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.notFound().build());
    }
}
