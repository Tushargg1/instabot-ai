package com.example.instagramreelai.repository;

import com.example.instagramreelai.entity.DmUserAccount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface DmUserAccountRepository extends JpaRepository<DmUserAccount, UUID> {
    Optional<DmUserAccount> findByIgsid(String igsid);
    Optional<DmUserAccount> findByInstagramUsernameIgnoreCase(String instagramUsername);
}
