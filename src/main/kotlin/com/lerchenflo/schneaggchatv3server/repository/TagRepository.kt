package com.lerchenflo.schneaggchatv3server.repository

import com.lerchenflo.schneaggchatv3server.tags.model.Tag
import org.springframework.data.mongodb.repository.MongoRepository

interface TagRepository : MongoRepository<Tag, String>
