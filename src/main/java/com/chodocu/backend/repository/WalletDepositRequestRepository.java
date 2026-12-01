package com.chodocu.backend.repository;

import com.chodocu.backend.entity.WalletDepositRequest;
import com.chodocu.backend.enums.DepositStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface WalletDepositRequestRepository extends JpaRepository<WalletDepositRequest, Long> {
    Optional<WalletDepositRequest> findByDepositCodeIgnoreCase(String depositCode);

    List<WalletDepositRequest> findByUserIdOrderByCreatedAtDesc(Long userId);

    Page<WalletDepositRequest> findByStatusOrderByCreatedAtDesc(DepositStatus status, Pageable pageable);

    Page<WalletDepositRequest> findAllByOrderByCreatedAtDesc(Pageable pageable);

    long countByStatus(DepositStatus status);

    boolean existsByProviderRef(String providerRef);
}
