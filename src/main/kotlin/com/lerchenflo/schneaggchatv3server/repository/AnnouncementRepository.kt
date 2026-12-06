package com.lerchenflo.schneaggchatv3server.repository

import com.lerchenflo.schneaggchatv3server.announcement.model.Announcement
import org.springframework.data.mongodb.repository.MongoRepository
import kotlin.time.Instant

interface AnnouncementRepository : MongoRepository<Announcement, Long> {
    fun findByIdGreaterThanAndExpiresAtAfterOrderByIdDesc(id: Long, now: Instant): List<Announcement>
    fun findAllByOrderByIdDesc(): List<Announcement>
}
