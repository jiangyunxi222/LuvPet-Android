package io.bandorilove.lovepet;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import android.util.Log;

/** Routes containers to the native model importer or the current workshop protocol. */
final class RolePackage {
    static final String PICK_MODEL = "请选择 WPK、LPK 或 Live2D 模型 JSON。";

    private RolePackage() {}

    static JSONObject loadArchive(ModelStore.ZipSource source, File output, String extension, JSONObject workshop) throws Exception {
        switch (extension) {
            case "wpk": return WorkshopPackage.load(source, output);
            case "lpk": {
                if (source.invalidConfiguration || PortableConfig.isPortable(source)) {
                    JSONObject configured = source.invalidConfiguration ? null : withOptionalConfig(output, staged -> PortableConfig.load(source, staged));
                    if (configured != null) return configured;
                    return ViewerPackage.loadLpk(source, output, workshop).put("configSkipped", true);
                }
                return ViewerPackage.loadLpk(source, output, workshop);
            }
            default: throw new IOException(PICK_MODEL);
        }
    }

    interface ConfigLoader {
        JSONObject load(File staged) throws Exception;
    }

    static JSONObject withOptionalConfig(File output, ConfigLoader load) throws IOException {
        File temp = Files.createTempDirectory(output.getParentFile().toPath(), ".role-config-").toFile();
        File staged = new File(temp, output.getName());
        try {
            if (!staged.mkdir()) throw new IOException("无法创建配置暂存目录");
            JSONObject session;
            try {
                session = load.load(staged);
            } catch (Exception error) {
                Log.w("LuvPet", "Skipping invalid optional role config: " + error.getClass().getSimpleName());
                return null;
            }
            File[] files = staged.listFiles();
            if (files == null) throw new IOException("无法读取配置暂存目录");
            List<File> moved = new ArrayList<>();
            try {
                for (File file : files) {
                    File target = new File(output, file.getName());
                    Files.move(file.toPath(), target.toPath());
                    moved.add(target);
                }
            } catch (IOException error) {
                for (File file : moved) ModelStore.delete(file);
                throw error;
            }
            return session;
        } finally {
            ModelStore.delete(temp);
        }
    }
}
