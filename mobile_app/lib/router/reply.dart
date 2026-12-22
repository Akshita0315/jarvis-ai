/// What to tell the user after a command.
typedef Reply = ({String text, bool ok});

/// Said when no phrase matches and there is no PC to ask.
const notConnected =
    'I cannot do that offline. Connect your PC in JARVIS to ask Claude.';
