package com.lifekit.backend.task.entity;

import com.lifekit.backend.life.entity.LifeEntry;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Table(
        name = "task_share_fields",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_shared_field",
                columnNames = {"share_setting_id", "life_entry_id"}))
public class TaskShareField {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "share_setting_id", nullable = false)
    private TaskShareSetting shareSetting;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "life_entry_id", nullable = false)
    private LifeEntry lifeEntry;

    public TaskShareField(
            TaskShareSetting shareSetting, LifeEntry lifeEntry) {

        this.shareSetting = shareSetting;
        this.lifeEntry = lifeEntry;
    }
}
