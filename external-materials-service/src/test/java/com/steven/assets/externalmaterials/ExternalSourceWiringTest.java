package com.steven.assets.externalmaterials;

import com.steven.assets.externalmaterials.service.ExchangeRatePoller;
import com.steven.assets.externalmaterials.service.port.BankFxSpotSourcePort;
import java.lang.reflect.Constructor;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.util.ClassUtils;
import static org.assertj.core.api.Assertions.assertThat;

/** 只掃描元件定義而不建立實例：每個來源介面的注入點都要對到唯一元件或明確名稱（Task 703）。 */
class ExternalSourceWiringTest {
    private static final String BASE = "com.steven.assets.externalmaterials";

    @Test
    void everySourcePortInjectionResolvesToExactlyOneComponent() throws Exception {
        var beans = scan();
        List<String> problems = new ArrayList<>();
        int checked = 0;
        for (String name : beans.getBeanDefinitionNames()) {
            Class<?> type = beans.getType(name);
            if (type == null || !type.getName().startsWith(BASE)) continue;
            for (Parameter parameter : constructor(type).getParameters()) {
                Class<?> dependency = parameter.getType();
                if (!dependency.getName().startsWith(BASE + ".service.port.")) continue;
                checked++;
                List<String> candidates = List.of(beans.getBeanNamesForType(dependency));
                Qualifier qualifier = parameter.getAnnotation(Qualifier.class);
                boolean resolved = qualifier == null ? candidates.size() == 1 : candidates.contains(qualifier.value());
                if (!resolved) problems.add(type.getSimpleName() + " <- " + dependency.getSimpleName() + " " + candidates);
            }
        }
        assertThat(problems).isEmpty();
        assertThat(checked).isGreaterThan(20);
    }

    @Test
    void bankSpotSourcesAreInjectedByNameInOriginalPriorityOrder() throws Exception {
        assertThat(scan().getBeanNamesForType(BankFxSpotSourcePort.class))
                .containsExactlyInAnyOrder("botFxFetchClient", "megaFxFetchClient");
        Parameter[] parameters = constructor(ExchangeRatePoller.class).getParameters();
        assertThat(parameters[0].getAnnotation(Qualifier.class).value()).isEqualTo("botFxFetchClient");
        assertThat(parameters[1].getAnnotation(Qualifier.class).value()).isEqualTo("megaFxFetchClient");
    }

    private static DefaultListableBeanFactory scan() {
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("fixture", Map.of("fubon.enabled", "true")));
        var beans = new DefaultListableBeanFactory();
        beans.setBeanClassLoader(ClassUtils.getDefaultClassLoader());
        new ClassPathBeanDefinitionScanner(beans, true, environment).scan(BASE + ".client", BASE + ".service",
                BASE + ".controller", BASE + ".config");
        return beans;
    }

    private static Constructor<?> constructor(Class<?> type) {
        Constructor<?>[] constructors = type.getDeclaredConstructors();
        for (Constructor<?> candidate : constructors) if (candidate.isAnnotationPresent(Autowired.class)) return candidate;
        if (constructors.length == 1) return constructors[0];
        for (Constructor<?> candidate : constructors) if (candidate.getParameterCount() == 0) return candidate;
        throw new IllegalStateException("無法判斷注入建構式：" + type.getName());
    }
}
