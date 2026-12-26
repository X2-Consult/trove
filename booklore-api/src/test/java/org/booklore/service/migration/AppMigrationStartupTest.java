package org.booklore.service.migration;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class AppMigrationStartupTest {

    /** A migration that isn't wired into the startup never runs. */
    @Test
    void runsEveryMigration() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AssignableTypeFilter(Migration.class));
        Set<String> migrations = scanner.findCandidateComponents("org.booklore.service.migration.migrations").stream()
                .map(bean -> bean.getBeanClassName())
                .collect(Collectors.toSet());

        Set<String> wired = Arrays.stream(AppMigrationStartup.class.getDeclaredFields())
                .map(Field::getType)
                .filter(Migration.class::isAssignableFrom)
                .map(Class::getName)
                .collect(Collectors.toSet());

        assertThat(migrations).isNotEmpty();
        assertThat(wired).containsExactlyInAnyOrderElementsOf(migrations);
    }
}
