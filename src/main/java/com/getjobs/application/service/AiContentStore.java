package com.getjobs.application.service;

import com.getjobs.application.entity.AiEntity;

import java.util.List;

/** AI 个人技能介绍与提示词内容存储抽象。 */
public interface AiContentStore {

    List<AiEntity> listAll();

    AiEntity findById(Long id);

    void insert(AiEntity entity);

    void updateById(AiEntity entity);

    int deleteById(Long id);
}
