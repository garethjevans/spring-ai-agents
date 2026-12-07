package com.example.agent.ui;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@Profile("ui")
@RequestMapping("/runs")
public class RunController {

    public record StartRequest(String cveId) {
    }

    public record DecisionRequest(boolean approved, String note, List<String> includeLines) {
    }

    private final RunService runs;

    public RunController(RunService runs) {
        this.runs = runs;
    }

    @PostMapping
    ResponseEntity<Map<String, String>> start(@RequestBody StartRequest request) {
        return ResponseEntity.accepted().body(Map.of("runId", runs.start(request.cveId())));
    }

    @GetMapping("/{id}")
    RunView get(@PathVariable String id) {
        return runs.view(id);
    }

    @GetMapping("/{id}/events")
    SseEmitter events(@PathVariable String id) {
        SseEmitter emitter = new SseEmitter(0L); // no timeout: an approval can wait a long time
        Runnable unsubscribe = runs.subscribe(id, event -> {
            try {
                emitter.send(SseEmitter.event().id(String.valueOf(event.seq())).data(event));
            }
            catch (IOException | IllegalStateException ex) {
                emitter.complete();
            }
        });
        emitter.onCompletion(unsubscribe);
        emitter.onTimeout(unsubscribe);
        emitter.onError(ex -> unsubscribe.run());
        return emitter;
    }

    @PostMapping("/{id}/decision")
    ResponseEntity<Void> decide(@PathVariable String id, @RequestBody DecisionRequest request) {
        runs.decide(id, request.approved(), request.note(), request.includeLines());
        return ResponseEntity.accepted().build();
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Map<String, String>> notFound(NoSuchElementException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", ex.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Map<String, String>> conflict(IllegalStateException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", ex.getMessage()));
    }
}
