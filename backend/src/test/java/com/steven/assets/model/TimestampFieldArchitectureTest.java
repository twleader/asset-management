package com.steven.assets.model;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;

import java.lang.reflect.Field;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 資料庫時間點欄位一律含時區，model 套件的時刻欄位一律用 Instant。 */
class TimestampFieldArchitectureTest {

    @Test
    void modelPackageDeclaresNoLocalDateTimeField() throws Exception {
        Resource[] classes = new PathMatchingResourcePatternResolver()
                .getResources("classpath*:com/steven/assets/model/**/*.class");
        var metadata = new CachingMetadataReaderFactory();
        List<String> offenders = new ArrayList<>();
        int inspected = 0;
        for (Resource resource : classes) {
            String name = metadata.getMetadataReader(resource).getClassMetadata().getClassName();
            if (name.endsWith("package-info")) continue;
            inspected++;
            for (Field field : Class.forName(name, false, getClass().getClassLoader()).getDeclaredFields()) {
                if (field.getType() == LocalDateTime.class) offenders.add(name + "." + field.getName());
            }
        }
        assertThat(inspected).isGreaterThan(50);
        assertThat(offenders).isEmpty();
    }
}
