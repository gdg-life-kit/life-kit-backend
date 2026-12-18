package com.lifekit.backend.task.repository;

import com.lifekit.backend.task.entity.Contact;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ContactRepository extends JpaRepository<Contact, Long> {}
