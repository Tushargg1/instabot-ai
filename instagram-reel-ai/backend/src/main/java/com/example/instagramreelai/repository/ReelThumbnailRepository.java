package com.example.instagramreelai.repository;

import com.example.instagramreelai.entity.ReelThumbnail;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface ReelThumbnailRepository extends JpaRepository<ReelThumbnail, UUID> {
}
