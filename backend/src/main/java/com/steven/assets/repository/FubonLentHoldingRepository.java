package com.steven.assets.repository;

import com.steven.assets.model.FubonLentHolding;
import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.Optional;

public interface FubonLentHoldingRepository extends Repository<FubonLentHolding, FubonLentHolding.IdKey> {

    List<FubonLentHolding> findBySnapshotIdOrderByStockCode(Long snapshotId);

    Optional<FubonLentHolding> findBySnapshotIdAndStockCode(Long snapshotId, String stockCode);

    FubonLentHolding save(FubonLentHolding holding);
}
