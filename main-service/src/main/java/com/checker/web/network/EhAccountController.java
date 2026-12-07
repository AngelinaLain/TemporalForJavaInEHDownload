package com.checker.web.network;

import com.checker.service.network.EhAccountService;
import com.checker.service.network.EhAccountService.AccountView;
import com.checker.service.network.EhAccountService.LoginRequest;
import com.checker.service.network.EhAccountService.SettingsRequest;
import com.checker.shared.Result;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.List;

/** Administrator API for EH forum sign-in and the encrypted gallery cookie pool. */
@RestController
@RequestMapping("/api/eh/accounts")
@PreAuthorize("hasRole('ADMIN')")
public class EhAccountController {
    private final EhAccountService service;

    public EhAccountController(EhAccountService service) { this.service = service; }

    @GetMapping public Result<List<AccountView>> list() { return Result.success(service.list()); }
    @PostMapping("/login") public Result<AccountView> login(@RequestBody LoginRequest request) throws IOException {
        try { return Result.success(service.login(request)); }
        catch (IllegalArgumentException | IOException failure) { return Result.error(400, failure.getMessage()); }
    }
    @PutMapping("/{id}") public Result<AccountView> update(@PathVariable String id, @RequestBody SettingsRequest request) {
        try { return Result.success(service.update(id, request)); }
        catch (IllegalArgumentException failure) { return Result.error(400, failure.getMessage()); }
    }
    @DeleteMapping("/{id}") public Result<Void> delete(@PathVariable String id) {
        try { service.delete(id); return Result.success(); }
        catch (IllegalArgumentException failure) { return Result.error(400, failure.getMessage()); }
    }
}
