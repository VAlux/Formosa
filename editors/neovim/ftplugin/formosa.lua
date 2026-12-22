if vim.b.did_ftplugin then return end
vim.b.did_ftplugin = true
vim.bo.expandtab = true
vim.bo.shiftwidth = 2
vim.bo.tabstop = 2
vim.bo.softtabstop = 2
vim.bo.commentstring = "// %s"
vim.treesitter.start()
vim.b.undo_ftplugin = "setlocal expandtab< shiftwidth< tabstop< softtabstop< commentstring< | lua vim.treesitter.stop()"
