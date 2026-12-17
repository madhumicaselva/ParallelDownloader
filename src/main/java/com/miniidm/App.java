package com.miniidm;

import com.miniidm.core.LocalDemoServer;
import com.miniidm.ui.BenchmarkPane;
import com.miniidm.ui.DownloaderPane;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

/**
 * JavaFX Application entry point for Mini IDM (Multi-Threaded Download Manager).
 */
public class App extends Application {

    private static final long DEMO_FILE_SIZE_BYTES = 12L * 1024L * 1024L; // 12 MB
    private static final int DEMO_PER_CONNECTION_KBPS = 550;           // ~550 KB/s per thread

    private LocalDemoServer demoServer;
    private DownloaderPane downloaderPane;
    private BenchmarkPane benchmarkPane;

    @Override
    public void start(Stage stage) {
        demoServer = new LocalDemoServer(DEMO_FILE_SIZE_BYTES, DEMO_PER_CONNECTION_KBPS);

        benchmarkPane = new BenchmarkPane(demoServer);
        downloaderPane = new DownloaderPane(demoServer, benchmarkPane::setUrlIfEmpty);

        Label title = new Label("Mini IDM — Multi-Threaded Download Manager");
        title.getStyleClass().add("app-title");

        Label subtitle = new Label("ExecutorService • RandomAccessFile Parallel Byte Writes • CountDownLatch • Graceful Interruption Pause/Resume");
        subtitle.getStyleClass().add("app-subtitle");

        VBox header = new VBox(3, title, subtitle);
        header.getStyleClass().add("app-header");

        Tab downloaderTab = new Tab("Multi-Threaded Downloader", downloaderPane);
        downloaderTab.setClosable(false);

        Tab benchmarkTab = new Tab("Benchmark: 1 Thread vs. 8 Threads", benchmarkPane);
        benchmarkTab.setClosable(false);

        TabPane tabs = new TabPane(downloaderTab, benchmarkTab);

        BorderPane root = new BorderPane();
        root.setTop(header);
        root.setCenter(tabs);

        Scene scene = new Scene(root, 1140, 790);
        var cssUrl = App.class.getResource("/styles/dark-theme.css");
        if (cssUrl != null) {
            scene.getStylesheets().add(cssUrl.toExternalForm());
        }

        stage.setTitle("Mini IDM — Multi-Threaded Download Manager");
        stage.setMinWidth(940);
        stage.setMinHeight(680);
        stage.setScene(scene);
        stage.show();
    }

    @Override
    public void stop() {
        if (downloaderPane != null) {
            downloaderPane.shutdown();
        }
        if (benchmarkPane != null) {
            benchmarkPane.shutdown();
        }
        if (demoServer != null) {
            demoServer.close();
        }
    }

    public static void main(String[] args) {
        launch(args);
    }
}
