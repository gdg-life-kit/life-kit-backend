package com.lifekit.backend.life.entity;

import com.lifekit.backend.user.entity.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(name = "life_entries")
public class LifeEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "public_id", nullable = false, unique = true, length = 64)
    private String publicId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "owner_id", nullable = false)
    private User owner;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LifeCategory category;

    @Column(name = "label_ciphertext", nullable = false, length = 512)
    private String labelCiphertext;

    @Column(name = "value_ciphertext", nullable = false, columnDefinition = "TEXT")
    private String valueCiphertext;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public LifeEntry(
            String publicId,
            User owner,
            LifeCategory category,
            String labelCiphertext,
            String valueCiphertext) {

        this.publicId = publicId;
        this.owner = owner;
        this.category = category;
        this.labelCiphertext = labelCiphertext;
        this.valueCiphertext = valueCiphertext;
        this.createdAt = LocalDateTime.now(ZoneOffset.UTC);
        this.updatedAt = this.createdAt;
    }

    public void update(
            LifeCategory category,
            String labelCiphertext,
            String valueCiphertext) {

        this.category = category;
        this.labelCiphertext = labelCiphertext;
        this.valueCiphertext = valueCiphertext;
        this.updatedAt = LocalDateTime.now(ZoneOffset.UTC);
    }
}
