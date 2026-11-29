package com.lerchenflo.schneaggchatv3server.repository

import com.lerchenflo.schneaggchatv3server.hobbies.model.Hobby
import org.springframework.data.mongodb.repository.MongoRepository

interface HobbyRepository : MongoRepository<Hobby, String>
