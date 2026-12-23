/// What to tell the user after a command.
typedef Reply = ({String text, bool ok});

/// Said when no phrase matches and Claude is not set up.
const notUnderstood =
    'I did not understand that. You can say, for example, message mom I am '
    'late, or, read my WhatsApp messages.';
