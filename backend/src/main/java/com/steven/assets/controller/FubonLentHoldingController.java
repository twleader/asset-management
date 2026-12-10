package com.steven.assets.controller;

import com.steven.assets.dto.FubonLentHoldingDto;
import com.steven.assets.service.FubonLentHoldingService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/snapshots/{id}/fubon-lent-holdings")
@RequiredArgsConstructor
public class FubonLentHoldingController {

    private final FubonLentHoldingService service;

    @GetMapping
    public FubonLentHoldingDto.Holdings read(@PathVariable Long id) {
        return service.read(id);
    }

    @PutMapping
    public FubonLentHoldingDto.Holdings confirm(
            @PathVariable Long id, @RequestBody FubonLentHoldingDto.Confirmation request) {
        return service.confirm(id, request);
    }
}
