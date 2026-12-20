package com.steven.assets.controller;

import com.steven.assets.dto.ExchangeRatePairDto;
import com.steven.assets.service.ExchangeRatePairService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

@RestController
@RequestMapping("/api/market-data/exchange-rate/pair")
@RequiredArgsConstructor
public class ExchangeRatePairController {

    private final ExchangeRatePairService service;

    @GetMapping
    public ExchangeRatePairDto history(@RequestParam(required = false) String base,
                                       @RequestParam(required = false) String quote,
                                       @RequestParam(defaultValue = "120") int months) {
        return service.history(base, quote, months);
    }

    @GetMapping("/export")
    public ResponseEntity<ByteArrayResource> export(
            @RequestParam(required = false) String base, @RequestParam(required = false) String quote,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end)
            throws IOException {
        var file = service.export(base, quote, start, end);
        var format = DateTimeFormatter.BASIC_ISO_DATE;
        String filename = file.code() + "_" + format.format(file.start()) + "_" + format.format(file.end()) + ".xlsx";
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString())
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .contentLength(file.content().length)
                .body(new ByteArrayResource(file.content()));
    }

    @PostMapping("/backfill")
    public ExchangeRatePairDto.Backfill backfill(@RequestParam(required = false) String base,
                                                 @RequestParam(required = false) String quote) {
        return service.backfill(base, quote);
    }
}
