package com.lynx.ad.support;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

class FlywayMigrationVersionTest {
    @Test void migrationVersionsAreUniqueAndMatchAcrossDatabaseVendors() throws Exception {
        assertEquals(versions("migration"), versions("migration-mysql"));
    }

    private Set<String> versions(String directory) throws Exception {
        var resources = new PathMatchingResourcePatternResolver()
                .getResources("classpath*:db/" + directory + "/V*__*.sql");
        assertTrue(resources.length > 0, directory);
        Set<String> versions = new TreeSet<>();
        var shared = new PathMatchingResourcePatternResolver().getResources("classpath*:db/shared/V*__*.class");
        for (var resource : java.util.stream.Stream.concat(java.util.Arrays.stream(resources), java.util.Arrays.stream(shared)).toList()) {
            String name = resource.getFilename();
            if (name.contains("$")) continue; // Nested records are not migrations.
            String version = name.substring(1, name.indexOf("__"));
            assertTrue(versions.add(version), "Duplicate migration version in " + directory + ": " + version);
        }
        return versions;
    }
}
