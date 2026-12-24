# Grok Build - by xAI

## Installation

```shell
# Install with npm (macOS, Linux, and Windows)
npm install -g @xai-official/grok

# Update to the latest version (replaces the binary that runs, unlike npm update)
grok update

# Uninstall
npm uninstall -g @xai-official/grok
```

> The official shell installer remains available as an alternative:
> `curl -fsSL https://x.ai/cli/install.sh | bash`
>
> via [x.ai/build](https://x.ai/build) &middot; [github.com/xai-org/grok-build](https://github.com/xai-org/grok-build)

## Get Version

```
% grok --version
```

## Update

```shell
grok update

# From 1.x to Grok 2
grok update --channel unified
```

## Usage

```
Usage: grok [options] [command]

Grok Build — agentic coding CLI by xAI

Options:
  --version   Show version number
  --help      Show help

Commands:
  git         Git operations with AI assistance
  mcp         Manage MCP servers
```
