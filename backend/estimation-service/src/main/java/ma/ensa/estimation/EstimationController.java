package ma.ensa.estimation;

import ma.ensa.tiko.context.Module;
import ma.ensa.tiko.context.TenantContextHolder;
import ma.ensa.tiko.context.WaitEstimateRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class EstimationController {
    @Module(Module.NONE)
    @PostMapping(WaitEstimateRequest.PATH)
    public WaitEstimateRequest.Result estimate(@RequestBody WaitEstimateRequest request) {
        var caller = TenantContextHolder.require();
        if (!caller.isService() || !"queue-service".equals(caller.subject())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        if (request.ahead() < 0 || request.ahead() > 1_000_000 || request.averageMinutes() < 1
                || request.averageMinutes() > 240 || request.capturedAt() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_ESTIMATE_INPUT");
        }
        return new WaitEstimateRequest.Result(request.calculate());
    }
}
