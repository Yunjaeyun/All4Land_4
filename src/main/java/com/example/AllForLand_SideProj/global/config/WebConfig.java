package com.example.AllForLand_SideProj.global.config;

import com.example.AllForLand_SideProj.domain.restaurant.service.RestaurantPhotoStorage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final String restaurantDir;

    public WebConfig(@Value("${app.upload.restaurant-dir}") String restaurantDir) {
        this.restaurantDir = restaurantDir;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        Path dir = Path.of(restaurantDir).toAbsolutePath().normalize();
        String location = dir.toUri().toString();
        if (!location.endsWith("/")) {
            location += "/";
        }
        registry.addResourceHandler(RestaurantPhotoStorage.URL_PREFIX + "**")
                .addResourceLocations(location);
    }
}