package com.cloudextensions.russian

import java.io.File

private fun jump(first: String, second: String, page: Int) =
    PageJump.to("https://a.example$first", PageRequest("https://a.example$second"), page)
        ?.url
        ?.removePrefix("https://a.example")

internal fun testPageJumps() {
    val cases =
        listOf(
            Triple("/videos", "/videos?page=2", "/videos?page=7"),
            Triple("/list?sort=2", "/list?sort=2&p=1", "/list?sort=2&p=6"),
            Triple("/list", "/list?start=24", "/list?start=144"),
            Triple("/new/", "/new/2/", "/new/7/"),
            Triple("/new/", "/new/page-2.html", "/new/page-7.html"),
            Triple("/latest/1/", "/latest/2/", "/latest/7/"),
            Triple("/top2/", "/top2/2/", "/top2/7/"),
            Triple("/c/", "/c/?mode=async&from=02", "/c/?mode=async&from=7"),
        )
    for ((first, second, expected) in cases) {
        val actual = jump(first, second, 7)
        verify(actual == expected, "Page jump $second: $actual")
    }
    verify(jump("/a/", "/a/2/", 2) == "/a/2/", "The second page stays as it is")
    verify(jump("/a/", "/a/?cursor=abc", 5) == null, "Unknown cursors are not guessed")
    verify(jump("/top2/", "/top2/next/", 5) == null, "A number of the list is not its page")

    val file = File.createTempFile("routes", ".json")
    try {
        file.delete()
        PageRoutes(file).set("/new/", PageRequest("https://a.example/new/2/"))
        val saved = PageRoutes(file)
        verify(
            saved.get("/new/", "https://a.example")?.url == "https://a.example/new/2/",
            "Page routes are kept",
        )
        verify(saved.get("/new/", "https://b.example") == null, "Routes of an old address")
    } finally {
        file.delete()
    }
}
