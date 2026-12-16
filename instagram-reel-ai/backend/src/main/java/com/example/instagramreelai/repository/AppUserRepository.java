package com.example.instagramreelai.repository;

import com.example.instagramreelai.entity.AppUser;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface AppUserRepository extends JpaRepository<AppUser, UUID> {
    Optional<AppUser> findByUsername(String username);
    Optional<AppUser> findByUsernameIgnoreCase(String username);
    Optional<AppUser> findByEmailIgnoreCase(String email);
    Optional<AppUser> findFirstByRoleOrderByCreatedAtAsc(String role);
    long countByRole(String role);
    boolean existsByUsername(String username);
    boolean existsByUsernameIgnoreCase(String username);
}
