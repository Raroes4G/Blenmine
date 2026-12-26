package blendermine.core;

import blendermine.core.link.LinkServer;
import blendermine.core.link.Message;
import blendermine.core.scene.SceneModel;
import blendermine.core.session.BlenderSession;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** A project made by the classic Blender, opened and edited in Blenmine, then read again by the classic one. */
final class ProjectProbe {
    private ProjectProbe() {}

    static void run(Path root) throws Exception {
        Path out = Probe.out;
        Path classic = root.resolve("build_windows_x64_vc18_Release/bin/Release/blender.exe");
        Path scripts = root.resolve("mod/core/src/test/python");
        Path project = out.resolve("Projet classique.blend"), world = out.resolve("world/external.blend");
        Files.deleteIfExists(project);
        Files.deleteIfExists(world);
        Probe.check("classic Blender makes a project",
                blender(classic, "--factory-startup", "-b", "--python", scripts.resolve("make_project.py").toString(), "--", project.toString()).contains("MADE"));

        Probe.link = new LinkServer();
        Probe.events.clear();
        Probe.session = BlenderSession.start(new BlenderSession.Options(root.resolve("runtime/blendermine-blender.exe"),
                out.resolve("session-" + System.currentTimeMillis()), out.resolve("project.log"), 1280, 720, 96,
                List.of("--factory-startup", project.toString(), "--python", root.resolve("blender/addon/start.py").toString(),
                        "--python", scripts.resolve("edit.py").toString()),
                Map.of("BLENDERMINE_PORT", "" + Probe.link.port(), "BLENDERMINE_TOKEN", Probe.link.token(), "BLENDERMINE_WORLD_FILE", world.toString())));
        SceneModel scene = Probe.scene;
        Probe.check("project opens", Probe.until(60, () -> scene.mesh("Arm") != null));
        Probe.pump(2500);
        Probe.shot("10_project");
        System.out.println("scene: " + scene);
        Probe.check("bevel applied", scene.mesh("Painted Cube").corners() > 36);
        SceneModel.Material painted = scene.material("Painted"), glow = scene.material("Glow");
        Probe.check("texture", painted != null && painted.texture().equals("Checker") && scene.texture("Checker").width() == 8 && painted.nearest());
        Probe.check("emission", glow != null && glow.emission()[1] > 0.8F);
        Probe.check("geometry nodes instances", scene.instances().stream().filter(i -> i.key().startsWith("Field>")).count() == 9);
        Probe.check("edit arrives", Probe.until(10, () -> scene.instances().stream()
                .anyMatch(i -> i.key().equals("Ball") && Math.abs(i.matrix()[11] - 3.5F) < 1e-4)));

        Probe.link.send(Message.of(Message.json("save")));
        Probe.check("saved", Probe.until(90, () -> Probe.events.stream().anyMatch(m -> m.type().equals("saved"))));
        Message saved = Probe.events.stream().filter(m -> m.type().equals("saved")).findFirst().orElseThrow();
        Probe.check("linked to the original, which is untouched", saved.string("linked").endsWith("Projet classique.blend") && saved.flag("ahead"));
        SceneModel.Animation animation = scene.animation();
        Probe.check("animation baked", animation != null && animation.frames == 40 && Math.abs(animation.fps - 20) < 0.01F);
        if (animation != null) {
            System.out.println("moving: " + animation.objects.keySet() + ", deforming: " + animation.meshes.keySet());
            Probe.check("keyframed object", animation.objects.containsKey("Painted Cube"));
            Probe.check("armature deforms the mesh", animation.meshes.containsKey("Arm"));
            Probe.check("shape keys", animation.meshes.containsKey("Ball"));
            SceneModel.ShapeTrack arm = animation.meshes.get("Arm");
            float[] rest = new float[arm.vertices() * 3], bent = rest.clone();
            animation.shape(arm, 0, rest);
            animation.shape(arm, 19, bent);
            Probe.check("the arm bends", top(rest) - top(bent) > 0.5F);
            SceneModel copy = SceneModel.read(new ByteArrayInputStream(SceneModel.toBytes(scene.snapshot())));
            Probe.check("display file keeps the animation", copy.toString().equals(scene.toString()));
        }
        // write the edit in the classic project, as the menu does
        com.google.gson.JsonObject back = Message.json("write_back");
        Probe.link.send(Message.of(back));
        Probe.check("written back", Probe.until(30, () -> Probe.events.stream().anyMatch(m -> m.type().equals("written_back"))));
        Probe.link.send(Message.of(Message.json("quit")));
        Probe.check("clean exit", Probe.session.join(30000) && Probe.session.exitCode() == 0);
        Probe.session.dispose();
        Probe.link.close();

        String check = blender(classic, "--factory-startup", "-b", project.toString(), "--python", scripts.resolve("check_project.py").toString());
        check.lines().filter(l -> l.startsWith("kept") || l.startsWith("LOST")).forEach(l -> System.out.println("  " + l));
        Probe.check("classic Blender reads the edited project", check.contains("CHECK OK"));
        check = blender(classic, "--factory-startup", "-b", world.toString(), "--python", scripts.resolve("check_project.py").toString());
        Probe.check("classic Blender reads the world copy", check.contains("CHECK OK"));
    }

    private static float top(float[] points) {
        float top = -1e9F;
        for (int i = 2; i < points.length; i += 3) {
            top = Math.max(top, points[i]);
        }
        return top;
    }

    private static String blender(Path executable, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of(executable.toString()));
        command.addAll(List.of(arguments));
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        builder.environment().remove("JAVA_TOOL_OPTIONS");
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        if (process.waitFor() != 0 || output.contains("Traceback")) {
            System.out.println(output);
        }
        return output;
    }
}
