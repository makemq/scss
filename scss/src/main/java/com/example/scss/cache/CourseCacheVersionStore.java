package com.example.scss.cache;

import com.example.scss.mapper.CourseCacheVersionMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CourseCacheVersionStore {
    private final CourseCacheVersionMapper mapper;

    public CourseCacheVersionStore(CourseCacheVersionMapper mapper) {
        this.mapper = mapper;
    }

    @Transactional(readOnly = true)
    public long readCurrentVersion() {
        return mapper.selectVersion();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long advanceInCurrentTransaction() {
        int updated = mapper.incrementVersion();
        if (updated != 1) {
            throw new IllegalStateException("无法递增 course_cache_version 版本（id=1），影响行数：" + updated);
        }
        return mapper.selectVersion();
    }
}
