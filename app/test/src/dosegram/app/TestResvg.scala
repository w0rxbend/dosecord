package dosegram.app

import java.nio.file.Files
import java.nio.file.Path

/** The resvg of this machine for a test that draws as on live: `DOSEGRAM_RESVG`, else the first on the `PATH`. With
  * `DOSEGRAM_REQUIRE_RESVG=true` a missing binary fails the test, otherwise the test is skipped.
  */
object TestResvg:
  def binary(): Path =
    val found = sys.env
      .get("DOSEGRAM_RESVG")
      .map(Path.of(_))
      .orElse(sys.env.getOrElse("PATH", "").split(':').iterator.filter(_.nonEmpty).map(Path.of(_, "resvg")).find(Files.isExecutable(_)))
    if sys.env.get("DOSEGRAM_REQUIRE_RESVG").contains("true") then munit.Assertions.assert(found.isDefined, "no resvg on the PATH")
    else munit.Assertions.assume(found.isDefined, "no resvg on the PATH")
    found.get
