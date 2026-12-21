
package com.tomato.live.eval.controller;

import com.tomato.live.eval.dto.EvalActorsRequest;
import com.tomato.live.eval.dto.EvalActorsResponse;
import com.tomato.live.eval.service.EvalActorsService;

import jakarta.validation.Valid;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/eval")
public class EvalActorsController {

    private final EvalActorsService evalActorsService;
    private final boolean evalEnabled;

    public EvalActorsController(
            EvalActorsService evalActorsService,
            @Value("${app.eval.enabled:false}") boolean evalEnabled) {
        this.evalActorsService = evalActorsService;
        this.evalEnabled = evalEnabled;
    }

    @PostMapping("/actors")
    public EvalActorsResponse createActors(
            @Valid @RequestBody EvalActorsRequest request) {

        if (!evalEnabled) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }

        return evalActorsService.createActors(request);
    }
}
