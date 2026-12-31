package cloud.aether.controller.api;

import cloud.aether.module.AetherModule;
import cloud.aether.module.ModuleContext;

import java.util.Map;

/** Packed into a jar by {@link ApiTest} and loaded through the module class loader. */
public class HelloModule implements AetherModule {
    @Override
    public void onEnable(ModuleContext context) {
        var word = context.config().path("word").asString("Hello");
        var password = context.config().path("password").asString();
        var notes = context.documents("notes");
        context.route("GET", "/greeting/{name}", "modules.hello.read", request ->
            Map.of("text", word + " " + request.variables().get("name") + request.query().getOrDefault("mark", "") + " " + password + " " + request.user()));
        context.route("POST", "/note", "modules.hello.write", request -> {
            notes.save("last", request.body());
            return null;
        });
        context.route("GET", "/note", "modules.hello.read", request -> notes.all().get("last"));
    }
}
