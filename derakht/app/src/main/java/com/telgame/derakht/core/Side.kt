package com.telgame.derakht.core

enum class Side {
    LEFT,
    RIGHT,
    NONE;

    fun opposite(): Side = when (this) {
        LEFT -> RIGHT
        RIGHT -> LEFT
        NONE -> NONE
    }
}
