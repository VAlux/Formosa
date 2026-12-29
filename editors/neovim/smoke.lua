local function check_tree(parser)
  local root = parser:parse()[1]:root()
  assert(not root:has_error(), vim.api.nvim_buf_get_name(0) .. "\n" .. root:sexpr())
  return root
end

local function check_buffer(path)
  vim.cmd.edit(vim.fn.fnameescape(path))
  assert(vim.bo.filetype == "formosa", path)
  assert(vim.bo.expandtab and vim.bo.shiftwidth == 2 and vim.bo.commentstring == "// %s")
  assert(vim.treesitter.highlighter.active[vim.api.nvim_get_current_buf()])
  local root = check_tree(vim.treesitter.get_parser())
  local query = assert(vim.treesitter.query.get("formosa", "highlights"))
  local captures = {}
  for id, node in query:iter_captures(root, 0) do
    captures[vim.treesitter.get_node_text(node, 0) .. ":" .. query.captures[id]] = true
  end
  assert(next(captures))
  return captures
end

for _, theme in ipairs({ "light", "dark" }) do
  vim.o.background = theme
  local flow = check_buffer("examples/calorie-goal.fz")
  assert(flow["TDEE:function"] and flow["TDEE:function.call"] and flow["scales by activity:label"])
  check_buffer("examples/focus-timer/main.fz")
  check_buffer("examples/console-snake.fz")
  assert(check_buffer("examples/verified-clamp.fz")["@requires:attribute"])
  local assets = check_buffer("examples/flight-control-system/ui.fz")
  assert(assets["appHeader:function.call"] and not assets["status:variable"])
  local page = check_buffer("examples/http-todo.fz")
  assert(page["taskRow:function"] and page["html:type.builtin"] and page["title:property"] and page["{{:punctuation.special"])
end

-- Compare incremental and fresh parses across changes to the indentation stack.
vim.cmd.enew()
vim.bo.filetype = "formosa"
local parser = vim.treesitter.get_parser()
local function edit(first, last, lines)
  vim.api.nvim_buf_set_lines(0, first, last, false, lines)
  local source = table.concat(vim.api.nvim_buf_get_lines(0, 0, -1, false), "\n")
  local fresh = vim.treesitter.get_string_parser(source:gsub("\n", "\r\n"), "formosa")
  assert(check_tree(parser):sexpr() == check_tree(fresh):sexpr())
end
edit(0, -1, { "flow A() -> int", "  x = 1", "  y = x", "", "flow B() -> int", "  z = 2" })
edit(1, 3, { "  y = do:", "    x = 1", "    yield x" })
edit(4, 6, {})
edit(1, 4, { "  y = 1" })
edit(2, 2, { "flow B() -> int" })
vim.api.nvim_buf_set_lines(0, 1, 2, false, { "  y = foo(" })
local root = parser:parse()[1]:root()
assert(root:has_error() and root:named_child(1):type() == "flow_declaration")
edit(1, 2, { "  y = foo()" })
edit(1, 2, { "  y = {", '    "items": [', "      1,", "      2", "    ]", "  }" })
edit(2, 6, { '    "items": [1, 2]' })
