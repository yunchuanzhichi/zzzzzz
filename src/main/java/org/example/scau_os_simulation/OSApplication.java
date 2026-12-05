package org.example.scau_os_simulation;

import atlantafx.base.theme.PrimerLight;
import javafx.animation.FadeTransition;
import javafx.animation.PauseTransition;
import javafx.animation.SequentialTransition;
import javafx.application.Application;
import javafx.fxml.FXMLLoader;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.StackPane;
import javafx.scene.Scene;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.example.scau_os_simulation.kernel.Kernel;

import java.io.IOException;

public class OSApplication extends Application
{

    private Kernel kernel;

    @Override
    public void start(Stage stage) throws IOException
    {
        // 全局激活 AtlantaFX (PrimerLight) 主题
        Application.setUserAgentStylesheet(new PrimerLight().getUserAgentStylesheet());

        kernel = new Kernel();
        kernel.initialize();

        // 加载界面
        FXMLLoader fxmlLoader = new FXMLLoader(OSApplication.class.getResource("main-view.fxml"));

        // 创建场景
        Scene scene = new Scene(fxmlLoader.load(), 1000, 720);

        // 加载自定义微调样式 (style.css)
        java.net.URL css = OSApplication.class.getResource("style.css");
        if (css != null)
        {
            scene.getStylesheets().add(css.toExternalForm());
        }

        stage.setTitle("操作系统模拟器 - AtlantaFX Edition");
        stage.setScene(scene);

        scene.addEventFilter(KeyEvent.KEY_PRESSED, event ->
        {
            if (event.getCode() == KeyCode.F11)
            {
                // 切换全屏状态 (如果是全屏就退出的，如果是窗口就全屏)
                stage.setFullScreen(!stage.isFullScreen());
                event.consume(); // 吞掉事件，防止传递给其他组件
            }
        });


        // --- 窗口与全屏设置 ---
        // 1. 禁用 JavaFX 默认在屏幕正中央弹出的大字提示
        stage.setFullScreenExitHint("");

        // 2. 在底部任务栏上方放置小字号全屏提示条（仅全屏时显示，随后淡出）
        Label fullScreenHint = new Label("按 ESC 退出全屏 | 按 F11 切换全屏");
        fullScreenHint.setMouseTransparent(true);
        fullScreenHint.setStyle("-fx-background-color: rgba(0, 0, 0, 0.52); -fx-text-fill: rgba(255, 255, 255, 0.92); -fx-font-size: 11px; -fx-padding: 3 10; -fx-background-radius: 10;");
        fullScreenHint.setVisible(false);

        PauseTransition hold = new PauseTransition(Duration.seconds(3.5));
        FadeTransition fade = new FadeTransition(Duration.millis(500), fullScreenHint);
        fade.setFromValue(1.0);
        fade.setToValue(0.0);
        SequentialTransition hintAnim = new SequentialTransition(hold, fade);
        hintAnim.setOnFinished(e -> fullScreenHint.setVisible(false));

        if (scene.getRoot() instanceof StackPane root) {
            StackPane.setAlignment(fullScreenHint, Pos.BOTTOM_CENTER);
            StackPane.setMargin(fullScreenHint, new Insets(0, 0, 54, 0));
            root.getChildren().add(fullScreenHint);
        }

        Runnable triggerHint = () -> {
            hintAnim.stop();
            fullScreenHint.setOpacity(1.0);
            fullScreenHint.setVisible(true);
            hintAnim.playFromStart();
        };

        // 3. 初始设为全屏并显示底部小字提示
        stage.setFullScreen(true);
        triggerHint.run();

        // 4. 监听全屏变化 (进入全屏时重现提示，退出全屏时隐藏提示并恢复窗口大小)
        stage.fullScreenProperty().addListener((obs, wasFullScreen, isFullScreen) ->
        {
            if (isFullScreen)
            {
                triggerHint.run();
            } else
            {
                hintAnim.stop();
                fullScreenHint.setVisible(false);
                stage.setWidth(1024);
                stage.setHeight(768);
                stage.centerOnScreen();
            }
        });

        stage.show();
    }

    @Override
    public void stop()
    {
        if (kernel != null)
        {
            kernel.shutdown();
        }
    }

    public static void main(String[] args)
    {
        launch();
    }
}