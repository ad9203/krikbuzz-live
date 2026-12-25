package krikbuzz_backend.config;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ApplicationPropertiesDefaultsTest {

    @Test
    void sqlLoggingDefaultsToFalseViaEnvironmentPlaceholders() throws Exception {
        Properties props = new Properties();
        try (InputStream in = new ClassPathResource("application.properties").getInputStream()) {
            props.load(in);
        }
        assertEquals("${JPA_SHOW_SQL:false}", props.getProperty("spring.jpa.show-sql"));
        assertEquals("${JPA_FORMAT_SQL:false}", props.getProperty("spring.jpa.properties.hibernate.format_sql"));
    }
}
