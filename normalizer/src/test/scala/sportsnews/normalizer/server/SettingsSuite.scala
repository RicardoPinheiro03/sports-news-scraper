package sportsnews.normalizer.server

class SettingsSuite extends munit.FunSuite:
  test("the port is 50051 when nothing is set"):
    assertEquals(Settings.read(Map.empty), Right(Settings(50051)))

  test("the port can be changed"):
    for port <- Seq(1, 6000, 65535) do
      assertEquals(Settings.read(Map("NORMALIZER_PORT" -> port.toString)), Right(Settings(port)))

  test("a wrong port gives a clear error"):
    for value <- Seq("", "abc", "0", "-1", "65536", "50051 ", "99999999999") do
      assertEquals(
        Settings.read(Map("NORMALIZER_PORT" -> value)),
        Left("NORMALIZER_PORT must be a number from 1 to 65535")
      )
