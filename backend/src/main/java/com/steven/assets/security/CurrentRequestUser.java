package com.steven.assets.security;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.Optional;

/**
 * 查詢目前 HTTP 請求的使用者代號，讓業務層不必自行判斷 Web 請求狀態。
 *
 * <p>{@link CurrentUserContext} 是 request scope bean，沒有請求時存取會拋例外，因此先確認請求存在。
 */
@Component
@RequiredArgsConstructor
public class CurrentRequestUser {

    private final CurrentUserContext currentUserContext;

    /** 沒有 HTTP 請求，或請求沒有使用者身分時回傳空值。 */
    public Optional<Long> effectiveUserId() {
        if (RequestContextHolder.getRequestAttributes() == null) return Optional.empty();
        return Optional.ofNullable(currentUserContext.getEffectiveUserId());
    }
}
