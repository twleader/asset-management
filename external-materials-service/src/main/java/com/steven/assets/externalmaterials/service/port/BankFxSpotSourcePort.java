package com.steven.assets.externalmaterials.service.port;

import com.steven.assets.externalmaterials.model.marketdata.FxSpotQuote;
import java.util.Optional;

/** 單一銀行的即期匯率來源；台銀與兆豐各有一個實作，注入時須指定名稱。 */
public interface BankFxSpotSourcePort {
    Optional<FxSpotQuote> fetchSpot(String currency);
}
