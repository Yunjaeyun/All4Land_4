package com.example.AllForLand_SideProj.domain.restaurant.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

@Slf4j
@Component
@Profile("!map-only")
public class RestaurantPhotoStorage {

    public static final String URL_PREFIX = "/uploads/restaurants/";
    private static final long MAX_BYTES = 5L * 1024 * 1024;
    private static final int HEADER_BYTES = 12;

    private final Path directory;

    public RestaurantPhotoStorage(@Value("${app.upload.restaurant-dir}") String directory) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
    }

    /** 사진 내용을 확인한 뒤 저장하고, 웹에서 접근할 주소를 돌려준다. */
    public String save(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("사진 파일을 선택해 주세요.");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new IllegalArgumentException("사진은 5MB 이하만 올릴 수 있어요.");
        }
        String extension = detectExtension(readHeader(file));
        String fileName = UUID.randomUUID() + extension;
        try {
            Files.createDirectories(directory);
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, directory.resolve(fileName), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("사진을 저장하지 못했어요.", e);
        }
        return URL_PREFIX + fileName;
    }

    /** 저장된 사진 파일을 지운다. 파일이 이미 없어도 조용히 넘어간다. */
    public void delete(String photoUrl) {
        if (photoUrl == null || !photoUrl.startsWith(URL_PREFIX)) {
            return;
        }
        String fileName = photoUrl.substring(URL_PREFIX.length());
        if (fileName.isBlank() || fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")) {
            return;
        }
        try {
            Files.deleteIfExists(directory.resolve(fileName));
        } catch (IOException e) {
            log.warn("맛집 사진 삭제 실패: {}", fileName, e);
        }
    }

    private byte[] readHeader(MultipartFile file) {
        try (InputStream in = file.getInputStream()) {
            byte[] header = in.readNBytes(HEADER_BYTES);
            if (header.length < HEADER_BYTES) {
                throw new IllegalArgumentException("jpg, png, webp 사진만 올릴 수 있어요.");
            }
            return header;
        } catch (IOException e) {
            throw new IllegalArgumentException("사진을 읽을 수 없어요. 다른 파일로 다시 시도해 주세요.");
        }
    }

    /** 확장자가 아니라 파일 앞부분의 시그니처로 형식을 확인한다. */
    private String detectExtension(byte[] h) {
        if ((h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF) {
            return ".jpg";
        }
        if ((h[0] & 0xFF) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G') {
            return ".png";
        }
        if (h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F'
                && h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P') {
            return ".webp";
        }
        throw new IllegalArgumentException("jpg, png, webp 사진만 올릴 수 있어요.");
    }
}