package com.keirogrid.merchant.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StoreRepository extends JpaRepository<StoreEntity,UUID> {
    List<StoreEntity> findAllByMerchantIdOrderByCreatedAtDescIdAsc(UUID merchantId);
    Optional<StoreEntity> findByIdAndMerchantId(UUID id,UUID merchantId);
}
