package com.steven.assets.repository;

import com.steven.assets.model.FubonLentHolding;
import org.springframework.data.repository.Repository;

import java.util.List;

public interface FubonLentHoldingRepository extends Repository<FubonLentHolding, FubonLentHolding.IdKey> {

    List<FubonLentHolding> findBySnapshotIdOrderByStockCode(Long snapshotId);

    FubonLentHolding save(FubonLentHolding holding);
}
