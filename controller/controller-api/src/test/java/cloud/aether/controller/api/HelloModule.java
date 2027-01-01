package cloud.aether.controller.api;

import cloud.aether.api.model.GroupBuilder;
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
        context.route("POST", "/lobbies/{name}", "modules.hello.write", request -> {
            context.groupAPI().create(GroupBuilder.server(request.variables().get("name"), "26.3").instances(0, 3).build()).join();
            context.groupAPI().edit(request.variables().get("name"), group -> group.priority(3)).join();
            return Map.of("groups", context.groupAPI().list().join().size(), "servers", context.serverAPI().list().join().size(),
                "players", context.playerAPI().list().join().size());
        });
        context.route("GET", "/note", "modules.hello.read", request -> notes.all().get("last"));
    }
}
