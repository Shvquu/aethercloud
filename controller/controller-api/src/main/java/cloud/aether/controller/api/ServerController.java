package cloud.aether.controller.api;

import cloud.aether.api.model.InstanceKind;
import cloud.aether.controller.core.ControllerCore;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/servers")
class ServerController extends InstanceEndpoints {
    ServerController(ControllerCore core) {
        super(InstanceKind.SERVER, core);
    }
}
