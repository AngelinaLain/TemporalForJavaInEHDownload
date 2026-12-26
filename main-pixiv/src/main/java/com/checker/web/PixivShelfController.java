package com.checker.web;

import com.checker.manager.archive.PixivCoverClient;
import com.checker.manager.komga.PixivKomgaManager;
import com.checker.manager.novel.PixivNovelManager;
import org.springframework.beans.factory.annotation.Value;
import com.checker.service.PixivShelfService;
import com.checker.service.PixivShelfService.*;
import com.checker.shared.Result;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

@RestController
@RequestMapping("/api/pixiv")
public class PixivShelfController {
    private final PixivShelfService shelf;
    private final PixivCoverClient covers;

    private final PixivNovelManager novels;
    private final PixivKomgaManager komga;
    private final String libraryId;

    public PixivShelfController(PixivShelfService shelf, PixivCoverClient covers, PixivNovelManager novels,
                                PixivKomgaManager komga, @Value("${pixiv.archive.komga-library-id:}") String libraryId) {
        this.novels = novels;
        this.komga = komga;
        this.libraryId = libraryId;
        this.shelf = shelf;
        this.covers = covers;
    }

    @PostMapping("/shelf")
    public Result<Shelf> find(@RequestBody Query query) { return Result.success(shelf.find(query)); }

    @GetMapping("/tags")
    public Result<List<Tag>> tags(@RequestParam(defaultValue = "") String term,
            @RequestParam(defaultValue = "") String related, @RequestParam(defaultValue = "") String scope,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "40") int size) {
        return Result.success(shelf.tags(term, related, scope, page, size));
    }

    @PutMapping("/tags")
    public Result<Void> edit(@RequestBody Tag tag) {
        shelf.update(tag);
        return Result.success();
    }

    @GetMapping("/shelf/{novelId}/progress")
    public Result<PixivKomgaManager.ReadProgress> progress(@PathVariable long novelId) {
        var row = novels.get(novelId);
        if (row == null || !"IMPORTED".equals(row.getStatus()) || row.getKomgaBookId() == null)
            throw new IllegalArgumentException("作品未入库");
        try {
            return Result.success(komga.readProgress(row.getKomgaBookId(), libraryId));
        } catch (IOException e) {
            return Result.error(503, "Komga 进度暂不可用");
        }
    }

    @GetMapping("/cover")
    public ResponseEntity<byte[]> cover(@RequestParam String url) {
        try {
            var uri = okhttp3.HttpUrl.parse(url);
            if (uri == null || !uri.isHttps() || !uri.host().equals("i.pximg.net") || uri.port()!=443
                    || !uri.username().isEmpty() || !uri.password().isEmpty()) return ResponseEntity.badRequest().build();
            var image = covers.download(uri.toString());
            return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePrivate())
                    .contentType(MediaType.parseMediaType(image.type())).body(image.bytes());
        } catch (IOException | IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
    }
}
