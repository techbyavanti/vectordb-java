package dev.vectordb.vectorization;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.util.Optional;

/**
 * Selects the kernels once, as Lucene's {@code VectorizationProvider} does: the Vector API version
 * when the JVM can read {@code jdk.incubator.vector}, else the scalar version with one log message.
 */
final class KernelLoader {

  private static final String MODULE = "jdk.incubator.vector";
  private static final String VECTORIZED_CLASS = "dev.vectordb.vectorization.PanamaKernels";
  private static final Logger LOG = System.getLogger(KernelLoader.class.getName());

  static final Optional<VectorKernels> VECTORIZED = loadVectorized();
  static final VectorKernels BEST = VECTORIZED.orElse(ScalarKernels.INSTANCE);

  private KernelLoader() {}

  private static Optional<VectorKernels> loadVectorized() {
    if (ModuleLayer.boot().findModule(MODULE).isEmpty()) {
      LOG.log(
          Level.INFO,
          "Vector API not readable; scalar scoring loops in use. For faster scans, start the JVM"
              + " with --add-modules "
              + MODULE);
      return Optional.empty();
    }
    try {
      Object kernels = Class.forName(VECTORIZED_CLASS).getDeclaredConstructor().newInstance();
      return Optional.of((VectorKernels) kernels);
    } catch (ReflectiveOperationException | LinkageError e) {
      LOG.log(Level.WARNING, "Vector API kernels not loaded; scalar scoring loops in use", e);
      return Optional.empty();
    }
  }
}
