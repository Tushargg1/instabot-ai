package com.example.instagramreelai.repository;

import com.example.instagramreelai.entity.UserReminder;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UserReminderRepository extends JpaRepository<UserReminder, UUID> {

    @Query("SELECT r FROM UserReminder r LEFT JOIN FETCH r.reel WHERE r.igsid = :igsid ORDER BY CASE WHEN r.status = 'PENDING' THEN 0 ELSE 1 END, r.remindAt ASC")
    List<UserReminder> findByIgsidOrdered(@Param("igsid") String igsid);

    Optional<UserReminder> findByIdAndIgsid(UUID id, String igsid);

    List<UserReminder> findByStatusAndRemindAtLessThanEqualOrderByRemindAtAsc(String status, Instant cutoff);

    long countByIgsidAndStatus(String igsid, String status);
}
