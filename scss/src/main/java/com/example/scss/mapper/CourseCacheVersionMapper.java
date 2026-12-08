package com.example.scss.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface CourseCacheVersionMapper {
    @Select("SELECT version FROM course_cache_version WHERE id = 1")
    Long findVersion();

    @Update("UPDATE course_cache_version SET version = version + 1 WHERE id = 1")
    int incrementVersion();

    default Long selectVersion() {
        Long version = findVersion();
        if (version == null) {
            throw new IllegalStateException("缺少 course_cache_version 版本记录（id=1）");
        }
        return version;
    }
}
