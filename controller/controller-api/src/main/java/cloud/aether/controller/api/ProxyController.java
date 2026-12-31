package cloud.aether.controller.api;

import cloud.aether.api.model.InstanceKind;
import cloud.aether.controller.core.ControllerCore;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/proxies")
class ProxyController extends InstanceEndpoints {
    ProxyController(ControllerCore core) {
        super(InstanceKind.PROXY, core);
    }
}
