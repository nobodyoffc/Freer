package com.fc.fc_ajdk.game;

/** The games this app knows, by the name messages use. */
public enum GameKind {
    GOMOKU("gomoku", new Gomoku()),
    CHESS("chess", new Chess()),
    XIANGQI("xiangqi", new Xiangqi()),
    GO9("go9", new Go(9)),
    GO19("go19", new Go(19));

    /** The {@code game} field. */
    public final String id;
    public final BoardGame rules;

    GameKind(String id, BoardGame rules) {
        this.id = id;
        this.rules = rules;
    }

    /** The rules of a game played with pieces that move, or null. */
    public PieceGame pieces() {
        return rules instanceof PieceGame p ? p : null;
    }

    /** The rules of Go, or null for any other game. */
    public Go go() {
        return rules instanceof Go g ? g : null;
    }

    public static GameKind of(String id) {
        for (GameKind k : values()) if (k.id.equals(id)) return k;
        return null;
    }
}
