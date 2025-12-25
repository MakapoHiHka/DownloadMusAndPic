package org.example;
import java.awt.Desktop;
import java.io.*;
import java.net.URL;
import java.nio.channels.Channels;
import java.nio.channels.ReadableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

public class Main {

    private static final String IN_FILE_TXT = "inFile.txt";
    private static final String MUSIC_DIR = "music";
    private static final String IMAGES_DIR = "images";

    private static final List<String> IMAGE_EXTENSIONS = Arrays.asList(".jpg", ".jpeg", ".png", ".gif", ".webp");

    private static final ExecutorService executor = Executors.newFixedThreadPool(5);
    private static final Map<Integer, String> trackToImageMap = new ConcurrentHashMap<>();

    public static void main(String[] args) {
        System.out.println("Загрузчик музыки и картинок");

        ensureDirectoriesExist();

        Thread downloadThread = new Thread(Main::downloadMusicAndImages);
        downloadThread.start();

        offerMusicPlayback();

        try {
            downloadThread.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("Основной поток прерван: " + e.getMessage());
        } finally {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void ensureDirectoriesExist() {
        try {
            Files.createDirectories(Paths.get(MUSIC_DIR));
            Files.createDirectories(Paths.get(IMAGES_DIR));
        } catch (IOException e) {
            System.err.println("Не удалось создать директории: " + e.getMessage());
        }
    }

    private static void downloadMusicAndImages() {
        System.out.println("\nНачало загрузки");
        List<String> musicUrls = new ArrayList<>();
        List<String> imageUrls = new ArrayList<>();

        try (BufferedReader reader = new BufferedReader(new FileReader(IN_FILE_TXT))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String url = line.trim();
                if (url.isEmpty()) continue;

                if (url.toLowerCase().endsWith(".mp3")) {
                    musicUrls.add(url);
                } else if (hasImageExtension(url)) {
                    imageUrls.add(url);
                }
            }
        } catch (IOException e) {
            System.err.println("Ошибка чтения файла URL: " + e.getMessage());
            return;
        }

        int totalTasks = musicUrls.size() + Math.min(musicUrls.size(), imageUrls.size());
        CountDownLatch latch = new CountDownLatch(totalTasks);
        AtomicInteger musicCount = new AtomicInteger(0);
        AtomicInteger imageCount = new AtomicInteger(0);

        for (int i = 0; i < musicUrls.size(); i++) {
            String musicUrl = musicUrls.get(i);
            String imageUrl = (i < imageUrls.size()) ? imageUrls.get(i) : null;
            downloadPair(musicUrl, imageUrl, i + 1, musicCount, imageCount, latch);
        }

        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("Загрузка прервана: " + e.getMessage());
            return;
        }

        System.out.println("\nЗагрузка завершена");
        System.out.println("Скачано музыки: " + musicCount.get() + " треков");
        System.out.println("Скачано картинок: " + imageCount.get() + " изображений");
        System.out.println("Связи установлены: " + trackToImageMap);
    }

    private static boolean hasImageExtension(String url) {
        String lower = url.toLowerCase();
        return IMAGE_EXTENSIONS.stream().anyMatch(lower::endsWith);
    }

    private static void downloadPair(String musicUrl, String imageUrl, int pairNumber,
                                     AtomicInteger musicCount, AtomicInteger imageCount,
                                     CountDownLatch latch) {
        String musicFile = MUSIC_DIR + "/track_" + pairNumber + ".mp3";
        String imageFile = null;

        if (imageUrl != null) {
            String ext = extractFileExtension(imageUrl).orElse(".jpg");
            imageFile = IMAGES_DIR + "/image_" + pairNumber + ext;
            trackToImageMap.put(pairNumber, imageFile);
            System.out.println("Установлена связь: трек " + pairNumber + " → " + imageFile);
        }

        System.out.println("Найдена музыка " + pairNumber + ": " + musicUrl);
        if (imageUrl != null) {
            System.out.println("Связанная картинка " + pairNumber + ": " + imageUrl);
        }

        // Скачиваем трек
        executor.submit(() -> {
            try {
                downloadFile(musicUrl, musicFile);
                System.out.println("Скачана музыка: " + musicFile);
                musicCount.incrementAndGet();
            } catch (IOException e) {
                System.err.println("Ошибка скачивания музыки " + pairNumber + ": " + e.getMessage());
            } finally {
                latch.countDown();
            }
        });

        // Скачиваем картинку (если есть)
        if (imageUrl != null) {
            String ext = extractFileExtension(imageUrl).orElse(".jpg");
            String localImageFile = IMAGES_DIR + "/image_" + pairNumber + ext; // ← новая переменная!
            trackToImageMap.put(pairNumber, localImageFile);
            System.out.println("Установлена связь: трек " + pairNumber + " → " + localImageFile);


            executor.submit(() -> {
                try {
                    downloadFile(imageUrl, localImageFile); // OK!
                    System.out.println("Скачана картинка: " + localImageFile); // ✅ OK!
                    imageCount.incrementAndGet();
                } catch (IOException e) {
                    System.err.println("Ошибка скачивания картинки " + pairNumber + ": " + e.getMessage());
                    trackToImageMap.remove(pairNumber);
                } finally {
                    latch.countDown();
                }
            });
        }
    }

    private static Optional<String> extractFileExtension(String url) {
        String cleanUrl = url.split("\\?")[0]; // убираем параметры запроса
        int lastDot = cleanUrl.lastIndexOf('.');
        if (lastDot > 0 && lastDot < cleanUrl.length() - 1) {
            String ext = cleanUrl.substring(lastDot).toLowerCase();
            if (IMAGE_EXTENSIONS.contains(ext)) {
                return Optional.of(ext);
            }
        }
        return Optional.empty();
    }

    private static void downloadFile(String fileUrl, String fileName) throws IOException {
        URL url = new URL(fileUrl);
        try (ReadableByteChannel rbc = Channels.newChannel(url.openStream());
             FileOutputStream fos = new FileOutputStream(fileName)) {
            fos.getChannel().transferFrom(rbc, 0, Long.MAX_VALUE);
        }
    }

    private static void offerMusicPlayback() {
        Scanner scanner = new Scanner(System.in);
        try {
            while (true) {
                File[] musicFiles = getSortedMusicFiles();
                if (musicFiles.length == 0) {
                    System.out.println("\nМузыка ещё не скачана. Ждём...");
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    continue;
                }

                printTrackList(musicFiles);
                System.out.println("r - Обновить список");
                System.out.println("0 - Выйти");
                System.out.print("Выберите трек: ");

                String input = scanner.nextLine().trim();
                if ("0".equals(input)) {
                    break;
                }
                if ("r".equalsIgnoreCase(input)) {
                    continue;
                }

                try {
                    int choice = Integer.parseInt(input);
                    if (choice < 1 || choice > musicFiles.length) {
                        System.out.println("Неверный номер трека!");
                        continue;
                    }

                    File selected = musicFiles[choice - 1];
                    int trackNumber = extractTrackNumber(selected.getName());
                    if (trackNumber == -1) {
                        System.out.println("Не удалось определить номер трека.");
                        continue;
                    }

                    playFile(selected);
                    System.out.println("Музыка запущена в системном проигрывателе.");

                    offerImageForTrack(trackNumber, scanner);
                    System.out.println("Нажмите Enter, чтобы продолжить...");
                    scanner.nextLine();

                } catch (NumberFormatException e) {
                    System.out.println("Пожалуйста, введите число.");
                }
            }
        } finally {
            scanner.close();
        }
    }

    private static File[] getSortedMusicFiles() {
        File dir = new File(MUSIC_DIR);
        File[] files = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".mp3"));
        if (files == null) return new File[0];
        Arrays.sort(files, Comparator.comparingInt(f -> extractTrackNumber(f.getName())));
        return files;
    }

    private static int extractTrackNumber(String fileName) {
        if (!fileName.startsWith("track_") || !fileName.endsWith(".mp3")) {
            return -1;
        }
        String numPart = fileName.substring(6, fileName.length() - 4);
        try {
            return Integer.parseInt(numPart);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static void printTrackList(File[] musicFiles) {
        System.out.println("\nДоступные треки");
        for (int i = 0; i < musicFiles.length; i++) {
            int trackNum = extractTrackNumber(musicFiles[i].getName());
            StringBuilder info = new StringBuilder((i + 1) + " - " + musicFiles[i].getName());
            String imgPath = trackToImageMap.get(trackNum);
            if (imgPath != null && Files.exists(Paths.get(imgPath))) {
                info.append(" [есть картинка]");
            } else if (imgPath != null) {
                info.append(" [картинка не найдена]");
            } else {
                info.append(" [нет картинки]");
            }
            System.out.println(info);
        }
    }

    private static void offerImageForTrack(int trackNumber, Scanner scanner) {
        String imagePath = trackToImageMap.get(trackNumber);
        if (imagePath == null) {
            System.out.println("Для трека " + trackNumber + " нет связанной картинки.");
            return;
        }
        Path imageFile = Paths.get(imagePath);
        if (!Files.exists(imageFile)) {
            System.out.println("Картинка для трека " + trackNumber + " не найдена на диске: " + imagePath);
            return;
        }

        System.out.print("Хотите открыть связанную картинку? (y/n): ");
        String answer = scanner.nextLine().trim();
        if ("y".equalsIgnoreCase(answer)) {
            openFile(imageFile.toFile());
        }
    }

    private static void playFile(File file) {
        openFile(file);
    }

    private static void openFile(File file) {
        if (!Desktop.isDesktopSupported()) {
            System.out.println("Открытие файлов не поддерживается на этой системе.");
            return;
        }
        Desktop desktop = Desktop.getDesktop();
        if (desktop.isSupported(Desktop.Action.OPEN)) {
            try {
                desktop.open(file);
            } catch (IOException e) {
                System.err.println("Не удалось открыть файл: " + file.getAbsolutePath() + " — " + e.getMessage());
            }
        } else {
            System.out.println("Система не поддерживает автоматическое открытие файлов.");
        }
    }
}