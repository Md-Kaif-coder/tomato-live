
package com.tomato.live.payment.controller;

import com.tomato.live.payment.dto.PaymentWebhookResponse;
import com.tomato.live.payment.service.PaymentWebhookService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
public class PaymentWebhookController {

    private final PaymentWebhookService paymentWebhookService;

    public PaymentWebhookController(
            PaymentWebhookService paymentWebhookService
    ) {
        this.paymentWebhookService = paymentWebhookService;
    }

    @PostMapping(
            value = "/webhook",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public PaymentWebhookResponse handleWebhook(
            @RequestBody byte[] rawBody,
            @RequestHeader(value = "X-Signature", required = false)
            String signature
    ) {
        return paymentWebhookService.processWebhook(rawBody, signature);
    }
}
