package candown;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.Objects;
import java.util.Timer;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.prefs.Preferences;
import java.util.stream.Stream;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.collections.ObservableList;
import javafx.concurrent.Task;
import javafx.concurrent.Worker;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.StackPane;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import org.w3c.dom.NodeList;
import org.w3c.dom.events.Event;
import org.w3c.dom.events.EventTarget;

/**
 * Application to view markdown files. It is possible to set auto-refresh which
 * updates the view if the file changes.
 *
 * @author Peter Hull
 */
public class CanDownFX extends Application {

    /// How often to check for file changes (ms)
    private static final int REFRESH_INTERVAL = 2500;
    /// Key for the SOURCE_FILE property of a tab.
    private static final Object SOURCE_FILE = new Object();
    /// Web engine in a tab
    private static final Object ENGINE = new Object();
    /// Watch key
    private static final Object KEY = new Object();
    /// Key for the UPDATE_TIME property of a tab.
    private static final Object UPDATE_TIME = new Object();
    private static final int MRU_MAX_SIZE = 5;

    /**
     * The main() method is ignored in correctly deployed JavaFX application.
     * main() serves only as fallback in case the application can not be
     * launched through deployment artifacts, e.g., in IDEs with limited FX
     * support. NetBeans ignores main().
     *
     * @param args the command line arguments
     */
    public static void main(String[] args) {
        launch(args);
    }
    /// The chooser used to open files
    private final FileChooser chooser = new FileChooser();
    /// A timer used for auto refresh events
    private final Timer autorefreshTimer = new Timer("autorefreshTimer", true);
    private final Renderer renderer;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    /// Reference to the tab pane Node
    private TabPane tabPane;
    private Stage mainStage;
    private ObservableList<MenuItem> recentFiles;
    private final WatchService watchService;
    final private Thread watchThread;

    /**
     * Create a new instance of this app.
     *
     * @throws java.io.IOException
     */
    public CanDownFX() throws IOException {
        Wrapper wrapper = new Wrapper();
        this.renderer = wrapper.getRenderer();
        watchService = FileSystems.getDefault().newWatchService();
        watchThread = new Thread(() -> {
            try {
                while (true) {
                    WatchKey key = watchService.take();
                    boolean events = !key.pollEvents().isEmpty();
                    key.reset();
                    if (events) {
                        Platform.runLater(CanDownFX.this::refreshAll);
                    }
                }
            } catch (InterruptedException xep) {
                try {
                    watchService.close();
                } catch (IOException ex) {
                    System.getLogger(CanDownFX.class.getName()).log(System.Logger.Level.ERROR, (String) null, ex);
                }
            }
        }, "Watcher");
    }

    /**
     * Start the application. This sets up the UI and adds in the event
     * handlers.
     *
     * @param primaryStage the stage which is the main one for the application.
     */
    @Override
    public void start(Stage primaryStage) {
        // store the main stage for later.
        this.mainStage = primaryStage;
        // Set app icon
        primaryStage.getIcons().addAll(Stream.of("star16.png", "star32.png", "star48.png", "star64.png")
                .map(s -> getClass().getResource(s).toString())
                .map(Image::new)
                .toList());

        // Create all menu items.
        Menu fileMenu = new Menu("File");
        MenuItem fileOpenMenu = new MenuItem("Open...");
        MenuItem fileExportMenu = new MenuItem("Export...");
        Menu fileRecentMenu = new Menu("Recent");
        MenuItem fileExitMenu = new MenuItem("Exit");
        Menu viewMenu = new Menu("View");
        MenuItem viewRefreshMenu = new MenuItem("Refresh");
        CheckMenuItem viewAutoRefreshMenu = new CheckMenuItem("Auto Refresh");

        // Assemble the menu bar
        fileMenu.getItems().addAll(fileOpenMenu, fileExportMenu, fileRecentMenu, new SeparatorMenuItem(), fileExitMenu);
        viewMenu.getItems().addAll(viewRefreshMenu, viewAutoRefreshMenu);
        MenuBar menuBar = new MenuBar();
        menuBar.getMenus().addAll(fileMenu, viewMenu);

        // Bind in the handlers
        fileOpenMenu.setOnAction(this::onOpen);
        fileExportMenu.setOnAction(this::onExport);

        recentFiles = fileRecentMenu.getItems();
        viewRefreshMenu.setOnAction(this::onRefresh);
        fileExitMenu.setOnAction(this::onExit);
        // disable the Refresh menu if auto-refresh is on (because not needed)
        viewRefreshMenu.disableProperty().bind(viewAutoRefreshMenu.selectedProperty());

        // create and store the tab pane
        tabPane = new TabPane();
        // Bind the list of tabs
        fileExportMenu.disableProperty().bind(Bindings.isEmpty(tabPane.getTabs()));

        // Add the menu and tab view to the root pane
        BorderPane root = new BorderPane();
        root.setTop(menuBar);
        root.setCenter(tabPane);

        // Set up the main (and only) scene.
        Scene scene = new Scene(root, 400, 600);
        primaryStage.setTitle("CanDown - Markdown Viewer");
        primaryStage.setScene(scene);
        primaryStage.show();

        loadMRU();
        watchThread.start();
        primaryStage.setOnHiding(eh -> watchThread.interrupt());

    }

    private void loadMRU() {
        // Load the preferences
        Preferences prefs = Preferences.userNodeForPackage(this.getClass());
        int n = prefs.getInt("MRU.N", 0);
        for (int i = 0; i < n; ++i) {
            String key = String.format("MRU.%d", i);
            String v = prefs.get(key, null);
            if (v != null) {
                Path f = Path.of(v);
                recentFiles.add(makeRecentItem(f));
            }
        }
    }

    private void refreshAll() {
        tabPane.getTabs().forEach(tab -> {
            try {
                this.loadTabContent(tab);
            } catch (IOException ex) {
                System.getLogger(CanDownFX.class.getName()).log(System.Logger.Level.ERROR, (String) null, ex);
            }
        });
    }

    /**
     * Refresh handler. Called when the View|Refresh menu is chosen.
     *
     * @param event the menu event.
     */
    private void onRefresh(ActionEvent event) {
        Tab tab = tabPane.getSelectionModel().getSelectedItem();
        if (tab != null) {
            try {
                loadTabContent(tab);
            } catch (IOException ex) {
                System.getLogger(CanDownFX.class.getName()).log(System.Logger.Level.ERROR, (String) null, ex);
            }
        }
    }

    /**
     * Exit handler. Called when the File|Exit menu is chosen.
     *
     * @param event the action event (not used)
     */
    private void onExit(ActionEvent event) {
        mainStage.close();
    }

    private void onOpen(ActionEvent event) {
        File f = chooser.showOpenDialog(mainStage);
        if (f != null) {
            Path p = f.toPath().toAbsolutePath();
            addToRecent(p);
            findOrOpen(p);
        }
    }

    private void findOrOpen(Path f) {
        for (Tab t : tabPane.getTabs()) {
            if (t.getProperties().get(SOURCE_FILE).equals(f)) {
                tabPane.getSelectionModel().select(t);
                return;
            }
        }
        try {
            openFile(f);
        } catch (IOException ex) {
            // TODO show user
            System.getLogger(CanDownFX.class.getName()).log(System.Logger.Level.ERROR, (String) null, ex);
        }
    }

    /**
     * Initialise the application. Do some things that don't need to be on the
     * application thread.
     */
    @Override
    public void init() {
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Markdown", "*.md", "*.markdown", "*.MD"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("All files", "*.*"));
    }

    /**
     * Load new file content for a tab. This happens asynchronously. The tab
     * must have had its SOURCE_FILE property set. If the file has not been
     * updated since it was loaded, don't do anything. If there's an error then
     * the content is set to be the exception message.
     * <p>
     * Note: must be called from the application thread.
     *
     * @param tab the tab to load.
     */
    private void loadTabContent(Tab tab) throws IOException {
        if (tab.getProperties().get(SOURCE_FILE) instanceof Path filename) {
            boolean needsReload = true;
            FileTime lastModified = Files.getLastModifiedTime(filename);
            if (tab.getProperties().get(UPDATE_TIME) instanceof FileTime updateTime) {
                needsReload = updateTime != lastModified;
            }
            if (needsReload) {
                tab.getProperties().put(UPDATE_TIME, lastModified);

                Task<String> reloader = new Task<>() {

                    @Override
                    protected String call() throws Exception {
                        String in = Files.readString(filename);
                        return renderer.render(in);

                    }

                };
                if (tab.getProperties().get(ENGINE) instanceof WebEngine webEngine) {
                    // Succeeded, show the content as html
                    reloader.setOnSucceeded(event -> {
                        Object value = event.getSource().getValue();
                        webEngine.loadContent(Objects.toString(value), "text/html");
                    });
                    // Failed, show exception as plain text
                    reloader.setOnFailed(event -> webEngine.loadContent(event.getSource().getException().toString(), "text/plain"));
                    // Actually do the work on a different thread.
                    executor.submit(reloader);
                }
            }
        }
    }

    /**
     * Open a new tab with the given file. This initialises the tab and then
     * defers loading to loadTabContent()
     *
     * @param path the ABSOLUTE file to use.
     */
    private void openFile(Path path) throws IOException {
        Tab tab = new Tab();
        WebView wv = new WebView();
        StackPane sp = new StackPane(wv);
        StackPane.setMargin(wv, new Insets(10.0));
        tab.setContent(sp);
        tab.setText(path.getFileName().toString());
        wv.setContextMenuEnabled(false);
        WebEngine engine = wv.getEngine();
        tab.getProperties().putAll(Map.of(SOURCE_FILE, path, ENGINE, engine));
        try {
            WatchKey key = path.getParent().register(watchService, StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_CREATE);
            if (key != null) {
                tab.getProperties().put(KEY, key);
            }
        } catch (IOException ex) {
            System.getLogger(CanDownFX.class.getName()).log(System.Logger.Level.ERROR, "Could not register path", ex);
        }

        // Disable any hyperlinks (taken from https://stackoverflow.com/a/33445383)
        engine.getLoadWorker().stateProperty().addListener((obs, oldval, newval) -> {
            if (Objects.equals(newval, Worker.State.SUCCEEDED)) {
                NodeList anchors = engine.getDocument().getElementsByTagName("a");
                for (int i = 0; i < anchors.getLength(); ++i) {
                    if (anchors.item(i) instanceof EventTarget target) {
                        target.addEventListener("click", Event::preventDefault, false);
                    }
                }
            }
        });
        tabPane.getTabs().add(tab);
        tabPane.getSelectionModel().select(tab);
        loadTabContent(tab);
    }

    /**
     * Stop the application. Shuts down the update timer and the execution
     * queue. Save any preferences
     *
     * @throws Exception if something goes wrong
     */
    @Override
    public void stop() throws Exception {
        autorefreshTimer.cancel();
        executor.shutdownNow();
        //Store preferences
        Preferences prefs = Preferences.userNodeForPackage(this.getClass());
        prefs.putInt("MRU.N", recentFiles.size());
        for (int i = 0; i < recentFiles.size(); ++i) {
            Path f = (Path) recentFiles.get(i).getUserData();
            prefs.put(String.format("MRU.%d", i), f.toString());
        }
        prefs.sync();
        executor.awaitTermination(10, TimeUnit.SECONDS);
    }

    private void onOpenRecent(ActionEvent event) {
        javafx.event.EventTarget target = event.getTarget();
        if (target instanceof MenuItem m) {
            if (m.getUserData() instanceof Path f) {
                findOrOpen(f);
            }
        }
    }

    private void addToRecent(Path f) {
        MenuItem found = null;
        for (MenuItem recentFile : recentFiles) {
            if (Objects.equals(f, recentFile.getUserData())) {
                // Found it
                found = recentFile;
                break;
            }
        }
        if (found == null) {
            MenuItem item = makeRecentItem(f);
            if (recentFiles.size() > MRU_MAX_SIZE) {
                recentFiles.remove(recentFiles.size() - 1);
            }
            recentFiles.add(0, item);
        } else {
            // jump the found one up to the top
            recentFiles.remove(found);
            recentFiles.add(0, found);
        }
    }

    private MenuItem makeRecentItem(Path path) {
        // Add new
        MenuItem item = new MenuItem(path.getFileName().toString());
        item.setUserData(path);
        item.setOnAction(this::onOpenRecent);
        return item;
    }

    private void onExport(ActionEvent event) {
        Tab currentTab = tabPane.getSelectionModel().getSelectedItem();
        if (currentTab.getProperties().get(SOURCE_FILE) instanceof File file) {
            try {
                String content = Files.readString(file.toPath(), StandardCharsets.UTF_8);
                String html = renderer.render(content);
                // TODO
                Files.writeString(Path.of("test.html"), html, StandardCharsets.UTF_8);
            } catch (IOException ex) {
                Logger.getLogger(CanDownFX.class.getName()).log(Level.SEVERE, null, ex);
            }
        }
    }

}
