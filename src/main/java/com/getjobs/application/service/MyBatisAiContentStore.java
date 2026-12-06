package com.getjobs.application.service;

import com.getjobs.application.entity.AiEntity;
import com.getjobs.application.mapper.AiMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/** 完整模式下的 MyBatis AI 内容存储实现。 */
@Component
@RequiredArgsConstructor
public class MyBatisAiContentStore implements AiContentStore {

    private final AiMapper aiMapper;

    @Override
    public List<AiEntity> listAll() {
        return aiMapper.selectList(null);
    }

    @Override
    public AiEntity findById(Long id) {
        return aiMapper.selectById(id);
    }

    @Override
    public void insert(AiEntity entity) {
        aiMapper.insert(entity);
    }

    @Override
    public void updateById(AiEntity entity) {
        aiMapper.updateById(entity);
    }

    @Override
    public int deleteById(Long id) {
        return aiMapper.deleteById(id);
    }
}
