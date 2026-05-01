package shared

import scala.util.Using

object Resources:

  def load(resourcePath: String): Option[String] =
    Option(getClass.getClassLoader.getResourceAsStream(resourcePath))
      .map(input => Using.resource(input)(in => new String(in.readAllBytes(), "UTF-8")))
