package com.checker.web;

import com.checker.model.dataobject.PixivCollection;
import com.checker.model.dataobject.PixivNovel;
import com.checker.model.dto.PixivCollectionRequest;
import com.checker.service.PixivCollectionService;
import com.checker.shared.Result;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.List;

@RestController
@RequestMapping("/api/pixiv/collections")
public class PixivCollectionController {
    private final PixivCollectionService service;
    public PixivCollectionController(PixivCollectionService service) { this.service = service; }
    @GetMapping public Result<List<PixivCollection>> list() { return Result.success(service.list()); }
    @PostMapping public Result<PixivCollection> create(@Valid @RequestBody PixivCollectionRequest request) {
        return Result.success(service.create(request));
    }
    @PutMapping("/{id}") public Result<PixivCollection> update(@PathVariable long id,
            @Valid @RequestBody PixivCollectionRequest request) throws IOException {
        return Result.success(service.update(id, request));
    }
    @DeleteMapping("/{id}") public Result<Void> delete(@PathVariable long id) throws IOException {
        service.delete(id); return Result.success();
    }
    @GetMapping("/{id}/books") public Result<List<PixivNovel>> books(@PathVariable long id) {
        return Result.success(service.books(id));
    }
    @PostMapping("/{id}/books") public Result<Void> addBooks(@PathVariable long id,
            @RequestBody List<Long> novelIds) throws IOException {
        service.addBooks(id, novelIds); return Result.success();
    }
}
