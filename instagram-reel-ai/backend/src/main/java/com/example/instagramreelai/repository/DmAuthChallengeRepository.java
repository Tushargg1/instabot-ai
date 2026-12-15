package com.example.instagramreelai.repository;

import com.example.instagramreelai.entity.DmAuthChallenge;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface DmAuthChallengeRepository extends JpaRepository<DmAuthChallenge, UUID> {
    Optional<DmAuthChallenge> findTopByInstagramUsernameIgnoreCaseAndUsedFalseOrderByCreatedAtDesc(String instagramUsername);
}
