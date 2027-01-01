// Timeout supervision check: a sidecar that hangs on a geometry op must be killed
// by SmlibKernelClient after the configured timeout.
// Usage:
//   java -Dsablestopnow.smlib.python=<python> \
//        -Dsablestopnow.smlib.sidecar=tools\smlibpy-backend\sidecar_slow.py \
//        -cp "<build classes>;<gson>;<annotations>" SmlibTimeoutCheck

import com.ovo.sablestopnow.geometry.api.BodyHandle;
import com.ovo.sablestopnow.geometry.api.GeometryError;
import com.ovo.sablestopnow.geometry.api.GeometryKernelException;
import com.ovo.sablestopnow.geometry.smlib.SmlibKernel;

public final class SmlibTimeoutCheck {

    private static int checks;
    private static int failures;

    private SmlibTimeoutCheck() {
    }

    private static void check(final boolean ok, final String message) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + message);
        }
    }

    public static void main(final String[] args) {
        if (System.getProperty("sablestopnow.smlib.timeoutMs") == null) {
            System.setProperty("sablestopnow.smlib.timeoutMs", "1500");
        }
        try (SmlibKernel kernel = SmlibKernel.open()) {
            check(kernel.alive(), "sidecar is alive after handshake");
            GeometryError.Code code = null;
            try {
                kernel.release(new BodyHandle(1L, "smlib"));
            } catch (final GeometryKernelException error) {
                code = error.error().code();
            }
            check(code == GeometryError.Code.KERNEL_TIMEOUT, "slow request times out");
            final long deadline = System.currentTimeMillis() + 3000L;
            while (kernel.alive() && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(20L);
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            check(!kernel.alive(), "sidecar process is killed after timeout");
        } catch (final Throwable error) {
            failures++;
            System.out.println("FAIL unexpected: " + error);
            error.printStackTrace(System.out);
        }
        System.out.println("SMLIB_TIMEOUT_CHECK=" + (failures == 0 ? "OK" : "FAIL")
                + " checks=" + checks + " failures=" + failures);
        if (failures > 0) {
            System.exit(1);
        }
    }
}
