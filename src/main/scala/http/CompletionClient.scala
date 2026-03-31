package http

trait CompletionClient:
  def complete(messages: Seq[ChatMessage], temperature: Double = 2.0): String
