package org.booklore;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Contact;
import io.swagger.v3.oas.annotations.info.Info;
import org.booklore.config.Branding;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

import org.booklore.config.BookmarkProperties;

@EnableScheduling
@EnableAsync
@EnableConfigurationProperties(BookmarkProperties.class)
@SpringBootApplication
@OpenAPIDefinition(info = @Info(title = "Maktabah API", version = "${app.version}",
        contact = @Contact(name = "Maktabah", url = Branding.URL)))
public class BookloreApplication {

    public static void main(String[] args) {
        SpringApplication.run(BookloreApplication.class, args);
    }
}
