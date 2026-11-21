package az.library.management;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Tətbiqin giriş nöqtəsi: Spring Boot-u işə salır. Bu paketdəki və alt paketlərdəki bütün komponentləri
 * (controller, servis, repository və s.) avtomatik tapıb qeydiyyata alır.
 */
@SpringBootApplication
public class Application {

    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
