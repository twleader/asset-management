package com.steven.assets.repository;

import com.steven.assets.model.FubonLentHolding;
import org.springframework.data.repository.Repository;

import java.util.List;
import java.util.Optional;

public interface FubonLentHoldingRepository extends Repository<FubonLentHolding, FubonLentHolding.IdKey> {

    List<FubonLentHolding> findBySnapshotIdOrderByStockCodeAscBrokerIdAsc(Long snapshotId);

    List<FubonLentHolding> findBySnapshotIdAndBrokerIdOrderByStockCode(Long snapshotId, Long brokerId);

    Optional<FubonLentHolding> findBySnapshotIdAndBrokerIdAndStockCode(
            Long snapshotId, Long brokerId, String stockCode);

    FubonLentHolding save(FubonLentHolding holding);
}
